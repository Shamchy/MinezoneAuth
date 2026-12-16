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
    private final UpdateCatalog catalog;
    private final String pin;
    private final SecureRandom rng = new SecureRandom();
    // Before SyncReport existed the client disconnected before downloading. Keep that
    // identity separate from a reported attempt, which alone may submit details/errors.
    private record LegacyLogin(UUID id, String name, long issued) {}
    private record Grant(java.net.InetAddress address, long expires, UUID player, long reportedAt, UpdateCatalog.Snapshot snapshot, LegacyLogin legacy) {}
    private final Map<String,Grant> grants = new java.util.concurrent.ConcurrentHashMap<>();

    private UpdateHost(Path config, List<String> names, CatalogListener listener) throws Exception {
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
        catalog = new UpdateCatalog(config, names, snapshot -> {
            if (active == this) listener.changed(snapshot.directory(), snapshot.names());
        });
    }

    @FunctionalInterface
    public interface CatalogListener {
        void changed(Path directory, List<String> names);
    }

    private Set<Path> pinnedRoots() {
        synchronized (UpdateHost.class) {
            var pinned = new HashSet<Path>();
            grants.values().forEach(g -> pinned.add(g.snapshot().root()));
            return pinned;
        }
    }

    private void expire() {
        long now = System.nanoTime();
        grants.values().removeIf(g -> now - g.expires() >= 0);
    }

    private static Channel listener;
    private static EventLoopGroup loops;
    private static volatile int boundPort;

    public static synchronized void reload(Path config, List<String> names) throws Exception {
        reload(config, names, (dir, selected) -> {});
    }

    public static void watch(Path config, CatalogListener changed) throws Exception {
        reload(config, null, changed);
    }

    private static synchronized void reload(Path config, List<String> names, CatalogListener changed) throws Exception {
        Path properties = config.resolve("host.properties");
        if (!Files.exists(properties)) { stop(); return; }
        Properties settings = new Properties();
        Path portFile = config.resolve("update-port.properties");
        if (Files.exists(portFile)) {
            try (var in = Files.newInputStream(portFile)) { settings.load(in); }
        }
        int port = Integer.parseInt(settings.getProperty("UpdateModpackPort", "0").trim());
        if (port < 0 || port > 65535) throw new IllegalArgumentException("Invalid UpdateModpackPort");
        var next = new UpdateHost(config, names, changed);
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
                } catch (Exception ex) { next.catalog.close(); stop(); throw ex; }
            }
        }
        var previous = active;
        active = next;
        if (previous != null) previous.catalog.close();
        var initial = next.catalog.current();
        if (initial != null) changed.changed(initial.directory(), initial.names());
        next.catalog.start(next::expire, next::pinnedRoots);
    }

    public static synchronized void stop() {
        var previous = active;
        active = null;
        if (previous != null) previous.catalog.close();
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

    public record LoginOffers(LoginOffer required, OptionalOffer optional) {}

    public static LoginOffer offer(java.net.SocketAddress remote) {
        var offers = loginOffers(remote);
        return offers == null ? null : offers.required();
    }

    public static LoginOffers loginOffers(java.net.SocketAddress remote) {
        return loginOffers(remote, null, null);
    }

    public static synchronized LoginOffers loginOffers(java.net.SocketAddress remote, UUID id, String name) {
        var host = active;
        if (host == null || !(remote instanceof java.net.InetSocketAddress ip)) return null;
        long now = System.nanoTime();
        host.grants.values().removeIf(g -> now - g.expires() >= 0);
        if (host.grants.size() >= 4096) return null;
        String ticket = LoginOffer.issueTicket(host.rng, boundPort);
        var snapshot = host.catalog.current();
        if (snapshot == null) return null;
        var legacy = id == null ? null : new LegacyLogin(id, name, System.currentTimeMillis());
        host.grants.put(ticket,new Grant(ip.getAddress(),now + java.util.concurrent.TimeUnit.MINUTES.toNanos(30),null,0,snapshot,legacy));
        var required = new LoginOffer(host.pin,ticket,snapshot.index());
        return new LoginOffers(required, snapshot.optional());
    }

    /** Returns false only when the reporting client is leaving to update. */
    public static boolean acceptReport(LoginOffer offer, UUID player, String name, SyncReport report) {
        var host = active;
        if (host == null || offer == null || player == null) return true;
        var grant = host.grants.get(offer.ticket());
        if (grant == null || grant.snapshot().index() != offer.index() || grant.player() != null || System.nanoTime() >= grant.expires()) return true;
        long now = System.currentTimeMillis();
        boolean clean = report == SyncReport.CLEAN;
        if (clean) host.grants.remove(offer.ticket(),grant);
        else host.grants.replace(offer.ticket(),grant,new Grant(grant.address(),grant.expires(),player,now,grant.snapshot(),null));
        if (!clean) SyncTracker.begin(player,name,report,now);
        return clean;
    }

    private UpdateCatalog.Snapshot authorized(byte[] key, java.net.SocketAddress remote) {
        if (active != this) return null;
        if (MessageDigest.isEqual(token,key)) return catalog.current();
        Grant grant = grants.get(HexFormat.of().formatHex(key));
        return grant != null && System.nanoTime()-grant.expires()<0 &&
            remote instanceof java.net.InetSocketAddress ip && ip.getAddress().equals(grant.address()) ? grant.snapshot() : null;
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
            if (used || buf.readableBytes() > 128) { buf.skipBytes(buf.readableBytes()); ctx.close(); return; }
            if (buf.readableBytes() < 64) return;
            int start = buf.readerIndex();
            String hash = ByteBufUtil.hexDump(buf,start+32,32);
            int length = Pack.DETAILS.equals(hash) ? 128 : 64;
            if (buf.readableBytes() < length) return;
            if (buf.readableBytes() != length) { buf.skipBytes(buf.readableBytes()); ctx.close(); return; }
            used = true;
            byte[] key = new byte[32];
            buf.readBytes(key).skipBytes(32);
            var snapshot = authorized(key,ctx.channel().remoteAddress());
            if (snapshot == null) { ctx.close(); return; }
            if (Pack.DETAILS.equals(hash)) {
                var grant = grants.get(HexFormat.of().formatHex(key));
                byte[] mask = new byte[64];
                buf.readBytes(mask);
                var bits = BitSet.valueOf(mask);
                var manifest = snapshot.manifest();
                if (grant != null && grant.player() != null && bits.length() <= manifest.size()) {
                    var files = bits.stream().mapToObj(i -> manifest.get(i).name()).toList();
                    SyncTracker.details(grant.player(),grant.reportedAt(),files);
                }
                ctx.writeAndFlush(ctx.alloc().buffer(8).writeLong(0)).addListener(ChannelFutureListener.CLOSE);
                return;
            }
            if (Pack.FAILURE.equals(hash)) {
                // A failed download can only update the report bound to this login ticket.
                String ticket = HexFormat.of().formatHex(key);
                Grant grant = grants.get(ticket);
                if (grant != null && grant.player() != null && grants.replace(ticket, grant,
                        new Grant(grant.address(),grant.expires(),null,0,grant.snapshot(),null))) {
                    SyncTracker.failed(grant.player(),grant.reportedAt(),System.currentTimeMillis());
                }
                ctx.writeAndFlush(ctx.alloc().buffer(8).writeLong(0)).addListener(ChannelFutureListener.CLOSE);
                return;
            }
            if (Pack.INDEX.equals(hash) || Pack.OPTIONAL_INDEX.equals(hash)) {
                byte[] data = Pack.INDEX.equals(hash) ? snapshot.index() : snapshot.optionalIndex();
                ctx.writeAndFlush(ctx.alloc().buffer(8+data.length).writeLong(data.length).writeBytes(data))
                    .addListener(ChannelFutureListener.CLOSE);
                return;
            }
            Path file = snapshot.objects().get(hash);
            if (file == null) { ctx.close(); return; }
            var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            ctx.channel().closeFuture().addListener(f -> channel.close());
            ctx.write(ctx.alloc().buffer(8).writeLong(channel.size()));
            String ticket = HexFormat.of().formatHex(key);
            var grant = grants.get(ticket);
            var transfer = ctx.writeAndFlush(new ChunkedNioFile(channel));
            if (grant != null && grant.legacy() != null) {
                transfer.addListener(done -> {
                    if (!done.isSuccess() || active != UpdateHost.this || grants.get(ticket) != grant
                            || System.nanoTime() >= grant.expires()) return;
                    var login = grant.legacy();
                    var names = snapshot.manifest().stream().filter(entry -> entry.hash().equals(hash))
                            .map(Pack.Entry::name).toList();
                    SyncTracker.downloaded(login.id(), login.name(), login.issued(), System.currentTimeMillis(), names);
                });
            }
            transfer.addListener(ChannelFutureListener.CLOSE);
        }
        @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable t) { ctx.close(); }
    }
}
