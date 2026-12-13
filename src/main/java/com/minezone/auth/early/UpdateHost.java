package com.minezone.auth.early;

import io.netty.buffer.*;
import io.netty.channel.*;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.ssl.*;
import io.netty.handler.stream.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import javax.net.ssl.KeyManagerFactory;

public final class UpdateHost {
    private static volatile UpdateHost active;
    private final SslContext ssl;
    private final byte[] token;
    private final byte[] index;
    private final String pin;
    private final SecureRandom rng = new SecureRandom();
    private record Grant(java.net.InetAddress address, long expires) {}
    private final Map<String,Grant> grants = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, Path> objects = new HashMap<>();

    private UpdateHost(Path config, List<String> names) throws Exception {
        Properties p = new Properties();
        try (var in = Files.newInputStream(config.resolve("host.properties"))) { p.load(in); }
        token = HexFormat.of().parseHex(p.getProperty("token"));
        if (token.length != 32) throw new IllegalArgumentException("Expected 32 byte token");
        char[] password = p.getProperty("password").toCharArray();
        var keys = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(config.resolve("host.p12"))) { keys.load(in, password); }
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, password);
        pin = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
            .digest(keys.getCertificate("mz").getEncoded()));
        ssl = SslContextBuilder.forServer(km).sslProvider(SslProvider.JDK).protocols("TLSv1.3").build();
        var entries = new ArrayList<Pack.Entry>();
        for (String name : names) {
            if (!name.endsWith(".jar")) continue;
            if (!Pack.safe(name)) throw new IllegalArgumentException("Unsupported jar name: " + name);
            Path file = config.resolve("client-updates").resolve(name);
            String hash = Pack.hash(file);
            entries.add(new Pack.Entry(name, Files.size(file), hash));
            objects.put(hash, file);
        }
        index = Pack.encode(entries);
    }

    private static Channel listener;
    private static EventLoopGroup loops;
    private static volatile int boundPort;

    public static synchronized void reload(Path config, List<String> names) throws Exception {
        Path properties = config.resolve("host.properties");
        if (!Files.exists(properties)) { stop(); return; }
        var next = new UpdateHost(config, names);
        Properties settings = new Properties();
        Path portFile = config.resolve("update-port.properties");
        if (Files.exists(portFile)) {
            try (var in = Files.newInputStream(portFile)) { settings.load(in); }
        }
        int port = Integer.parseInt(settings.getProperty("UpdateModpackPort", "0").trim());
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Invalid UpdateModpackPort");
        if (port != boundPort) {
            stop();
            if (port != 0) {
                loops = new io.netty.channel.nio.NioEventLoopGroup(2);
                try {
                    listener = new io.netty.bootstrap.ServerBootstrap().group(loops)
                        .channel(io.netty.channel.socket.nio.NioServerSocketChannel.class)
                        .childHandler(new ChannelInitializer<Channel>() {
                            @Override protected void initChannel(Channel ch) {
                                var host = active;
                                if (host == null) { ch.close(); return; }
                                ch.pipeline().addLast(new io.netty.handler.timeout.ReadTimeoutHandler(15),
                                    host.new Probe(true));
                            }
                        }).bind(port).syncUninterruptibly().channel();
                    boundPort = port;
                } catch (Exception ex) { stop(); throw ex; }
            }
        }
        active = next;
    }

    public static synchronized void stop() {
        active = null;
        boundPort = 0;
        if (listener != null) listener.close().syncUninterruptibly();
        // On Linux the selector may retain the listening descriptor until deregistration.
        // Reload runs on the server thread. Finish deregistration before a new bind.
        if (loops != null) loops.shutdownGracefully(0, 5, java.util.concurrent.TimeUnit.SECONDS)
            .syncUninterruptibly();
        listener = null;
        loops = null;
    }

    public static int port() { return boundPort; }

    public static String fingerprint() { return active == null ? null : active.pin; }

    public static LoginOffer offer(java.net.SocketAddress remote) {
        var host = active;
        if (host == null || !(remote instanceof java.net.InetSocketAddress ip)) return null;
        long now = System.nanoTime();
        host.grants.values().removeIf(g -> now - g.expires() >= 0);
        if (host.grants.size() >= 4096) return null;
        String ticket = LoginOffer.issueTicket(host.rng, boundPort);
        host.grants.put(ticket,new Grant(ip.getAddress(),now + java.util.concurrent.TimeUnit.MINUTES.toNanos(30)));
        return new LoginOffer(host.pin,ticket,host.index);
    }

    private boolean authorized(byte[] key, java.net.SocketAddress remote) {
        if (active != this) return false;
        if (MessageDigest.isEqual(token,key)) return true;
        Grant grant = grants.get(HexFormat.of().formatHex(key));
        return grant != null && System.nanoTime()-grant.expires()<0 &&
            remote instanceof java.net.InetSocketAddress ip && ip.getAddress().equals(grant.address());
    }

    public static void attach(ChannelPipeline pipeline) {
        var host = active;
        if (host != null) pipeline.addBefore("splitter", "mz_probe", host.new Probe(false));
    }

    private final class Probe extends ByteToMessageDecoder {
        private final boolean dedicated;
        Probe(boolean dedicated) { this.dedicated = dedicated; }
        @Override protected void decode(ChannelHandlerContext ctx, ByteBuf buf, List<Object> out) {
            int length = Math.min(4, buf.readableBytes());
            for (int i = 0; i < length; i++) {
                if (buf.getByte(buf.readerIndex()+i) != (byte)(Pack.MAGIC >>> (24-8*i))) {
                    if (dedicated) { buf.skipBytes(buf.readableBytes()); ctx.close(); return; }
                    ctx.pipeline().remove(this);
                    return;
                }
            }
            if (length < 4) return;
            buf.skipBytes(4);
            var p = ctx.pipeline();
            p.addAfter(ctx.name(), "mz_tls", ssl.newHandler(ctx.alloc()));
            p.addAfter("mz_tls", "mz_stream", new ChunkedWriteHandler());
            p.addAfter("mz_stream", "mz_request", new Request());
            p.remove(this);
        }
    }

    private final class Request extends ByteToMessageDecoder {
        private boolean used;
        @Override protected void decode(ChannelHandlerContext ctx, ByteBuf buf, List<Object> out) throws Exception {
            if (used || buf.readableBytes() > 64) { buf.skipBytes(buf.readableBytes()); ctx.close(); return; }
            if (buf.readableBytes() < 64) return;
            used = true;
            byte[] key = new byte[32], id = new byte[32];
            buf.readBytes(key).readBytes(id);
            if (!authorized(key,ctx.channel().remoteAddress())) { ctx.close(); return; }
            String hash = HexFormat.of().formatHex(id);
            if (Pack.INDEX.equals(hash)) {
                ctx.writeAndFlush(ctx.alloc().buffer(8+index.length).writeLong(index.length).writeBytes(index))
                    .addListener(ChannelFutureListener.CLOSE);
                return;
            }
            Path file = objects.get(hash);
            if (file == null) { ctx.close(); return; }
            var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            ctx.channel().closeFuture().addListener(f -> channel.close());
            ctx.write(ctx.alloc().buffer(8).writeLong(channel.size()));
            ctx.writeAndFlush(new ChunkedNioFile(channel)).addListener(ChannelFutureListener.CLOSE);
        }
        @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable t) { ctx.close(); }
    }
}
