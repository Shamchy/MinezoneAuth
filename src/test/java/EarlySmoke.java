import com.minezone.auth.early.*;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import java.nio.file.*;
import java.util.*;
import java.net.*;
import java.security.*;

public class EarlySmoke {
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("mz-test");
        Path mods=Files.createDirectory(root.resolve("mods"));
        Path fresh=root.resolve("generated");
        Setup.initialize(fresh);
        String identity=Pack.hash(fresh.resolve("host.p12"));
        Setup.initialize(fresh);
        if (!Pack.hash(fresh.resolve("host.p12")).equals(identity)) throw new AssertionError("Certificate rotation");
        System.out.println("PASS: certificate creation and reuse");
        Path files=Files.createDirectory(root.resolve("client-updates"));
        String name="custom-tab-compiler-0.4.1.jar";
        Files.copy(Path.of(args[0]),files.resolve(name));
        String token="ab".repeat(32);
        var proc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","keytool").toString(),
            "-genkeypair","-alias","mz","-keyalg","EC","-dname","CN=localhost","-storetype","PKCS12",
            "-keystore",root.resolve("host.p12").toString(),"-storepass","changeit").inheritIO().start();
        if(proc.waitFor()!=0) throw new Exception("keytool");
        var key=KeyStore.getInstance(root.resolve("host.p12").toFile(),"changeit".toCharArray());
        var pin=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getCertificate("mz").getEncoded()));
        Files.writeString(root.resolve("host.properties"),"password=changeit\ntoken="+token);
        UpdateHost.reload(root,List.of(name));
        var loop=new NioEventLoopGroup(2);
        try {
            var server=new ServerBootstrap().group(loop).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    protected void initChannel(Channel c) {
                        c.pipeline().addLast("splitter",new ChannelInboundHandlerAdapter(){
                            public void channelRead(ChannelHandlerContext ctx,Object msg){ctx.writeAndFlush(msg);}
                        });
                        UpdateHost.attach(c.pipeline());
                    }
                }).bind("127.0.0.1",0).sync().channel();
            int port=((InetSocketAddress)server.localAddress()).getPort();
            var offer=UpdateHost.offer(new InetSocketAddress("127.0.0.1",port));
            if(!offer.pin().equals(pin))throw new AssertionError("Wrong offer");
            var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
            var codec = net.minecraft.network.protocol.login.ClientboundCustomQueryPacket.STREAM_CODEC;
            codec.encode(buf,new net.minecraft.network.protocol.login.ClientboundCustomQueryPacket(42,offer));
            buf.markReaderIndex();
            var legacy = codec.decode(buf);
            if (legacy.transactionId()!=42 || !legacy.payload().id().equals(LoginOffer.ID) || buf.isReadable())
                throw new AssertionError("Vanilla query decode");
            buf.resetReaderIndex();
            if (buf.readVarInt()!=42 || !buf.readResourceLocation().equals(LoginOffer.ID))throw new AssertionError();
            var decoded=LoginOffer.read(buf);
            if (!decoded.ticket().equals(offer.ticket()) || !Arrays.equals(decoded.index(),offer.index()) || buf.isReadable())
                throw new AssertionError("Updated query decode");
            buf.release();
            System.out.println("PASS: vanilla and new login query decoding");
            if (decoded.updatePort(port) != port) throw new AssertionError("Default game port");
            int separate;
            try (var reserved = new ServerSocket(0)) { separate = reserved.getLocalPort(); }
            Path settings = root.resolve("update-port.properties");
            Files.writeString(settings, "UpdateModpackPort="+separate);
            UpdateHost.reload(root,List.of(name));
            UpdateHost.reload(root,List.of(name));
            var dedicated = UpdateHost.offer(new InetSocketAddress("127.0.0.1",port));
            var wire = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
            dedicated.write(wire);
            var received = LoginOffer.read(wire);
            wire.release();
            if (received.updatePort(port) != separate) throw new AssertionError("Missing update port");
            for (int target : new int[]{separate, port}) {
                var testPeer = new UpdatePeer("127.0.0.1",target,pin,received.ticket());
                var entry = testPeer.check(mods).getFirst();
                testPeer.download(entry,Files.createTempDirectory(root,"download"),n->{});
            }
            Files.writeString(settings,"UpdateModpackPort=0");
            UpdateHost.reload(root,List.of(name));
            try (var socket = new Socket("127.0.0.1",separate)) { throw new AssertionError("Port still open"); }
            catch (ConnectException expected) {}
            Files.writeString(settings,"UpdateModpackPort="+separate);
            UpdateHost.reload(root,List.of(name));
            if (UpdateHost.port()!=separate) throw new AssertionError("Port rebind failed");
            Files.writeString(settings,"UpdateModpackPort=0");
            UpdateHost.reload(root,List.of(name));
            offer=UpdateHost.offer(new InetSocketAddress("127.0.0.1",port));
            System.out.println("PASS: dedicated TLS download, legacy port, reload and shutdown");
            var autoPeer=new UpdatePeer("127.0.0.1",port,offer.pin(),offer.ticket());
            if (!autoPeer.check(mods).equals(UpdatePeer.missing(mods,offer.index())))throw new AssertionError("Invalid offer");
            var wrong=UpdateHost.offer(new InetSocketAddress("192.0.2.1",port));
            try {new UpdatePeer("127.0.0.1",port,pin,wrong.ticket()).check(mods);throw new AssertionError();}
            catch(java.io.IOException expected) {}
            System.out.println("PASS: login offer and IP-bound ticket");
            var player = UUID.randomUUID();
            var remote = new InetSocketAddress("127.0.0.1",port);
            var attempt = UpdateHost.offer(remote);
            if (!attempt.supportsReports() || UpdateHost.acceptReport(attempt,player,"Tester",
                    SyncReport.UPDATE))
                throw new AssertionError("Missing update not recorded");
            var reporter = new UpdatePeer("127.0.0.1",port,pin,attempt.ticket());
            reporter.reportMissing(BitSet.valueOf(new long[]{1}));
            if (!SyncTracker.list("Tester",System.currentTimeMillis()).contains(name)
                    || !SyncTracker.alerts(System.currentTimeMillis()).isEmpty())
                throw new AssertionError("Wrong missing file or premature warning");
            reporter.reportFailure();
            if (SyncTracker.alerts(System.currentTimeMillis()).size()!=1)
                throw new AssertionError("Download failure alert missing");
            var retry = UpdateHost.offer(remote);
            if (!UpdateHost.acceptReport(retry,player,"Tester",SyncReport.CLEAN))
                throw new AssertionError("Clean login blocked");
            if (SyncTracker.list(null,System.currentTimeMillis()).isEmpty())
                throw new AssertionError("Login alone cleared a report before authentication");
            SyncTracker.begin(player,"Tester",SyncReport.CLEAN,System.currentTimeMillis());
            reporter.reportFailure();
            if (!SyncTracker.list(null,System.currentTimeMillis()).isEmpty())
                throw new AssertionError("Old ticket reopened resolved alert");
            System.out.println("PASS: manifest discrepancy, TLS failure and clean recheck");
            try(var s=new Socket("127.0.0.1",port)){
                s.setSoTimeout(2000);
                s.getOutputStream().write(5);
                if(s.getInputStream().read()!=5) throw new AssertionError();
            }
            var peer=new UpdatePeer("127.0.0.1",port,pin,token);
            var needed=peer.check(mods);
            if(needed.size()!=1) throw new AssertionError();
            for(var bad : List.of(new UpdatePeer("127.0.0.1",port,"cd".repeat(32),token),
                    new UpdatePeer("127.0.0.1",port,pin,"00".repeat(32)))) {
                try { bad.check(mods);throw new AssertionError(); } catch(java.io.IOException expected) {}
            }
            Path old=Files.copy(Path.of(args[0]),mods.resolve("custom-tab-compiler-0.4.0.jar"));
            Path stage=Installer.stage(mods,autoPeer,needed,n->{});
            Path other=Files.writeString(mods.resolve("unrelated-1.0.jar"),"keep");
            Installer.apply(mods,stage);
            if(Files.exists(old)||!Files.exists(other)||!peer.check(mods).isEmpty())throw new AssertionError();
            if(Pack.safe("../bad.jar")||Pack.safe("bad%.jar"))throw new AssertionError();
            Path corrupt=Installer.stage(mods,peer,needed,n->{});
            Files.writeString(corrupt.resolve(name),"bad");
            try {Installer.apply(mods,corrupt);throw new AssertionError();}catch(java.io.IOException expected){}
            if(!peer.check(mods).isEmpty())throw new AssertionError();
            Path config=Files.createDirectories(root.resolve("config/minezoneauth"));
            Files.writeString(config.resolve("servers.properties"),"127.0.0.1@"+port+"="+pin+" "+token);
            Files.move(mods.resolve(name),old);
            int rc=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",Path.of(args[1]).toAbsolutePath().toString(),Installer.class.getName(),"preload",
                "127.0.0.1",Integer.toString(port)).directory(root.toFile()).inheritIO().start().waitFor();
            if(rc!=0 || !peer.check(mods).isEmpty())throw new AssertionError("Preload failed");
            Files.move(mods.resolve(name),old);
            Path conflict=Installer.stage(mods,peer,needed,n->{});
            Files.createDirectory(mods.resolve(name));
            try {Installer.apply(mods,conflict);throw new AssertionError();}catch(java.io.IOException expected){}
            if(!Files.exists(old))throw new AssertionError("Rollback failed");
            Files.delete(mods.resolve(name));
            Files.move(old,mods.resolve(name));
            System.out.println("PASS: standalone preload and rollback");
            Path migration=Files.createDirectories(root.resolve("migration/mods"));
            Files.copy(Path.of(args[2]),migration.resolve("minezoneauth-0.0.1.jar"));
            String next=Path.of(args[1]).getFileName().toString();
            Files.copy(Path.of(args[1]),files.resolve(next));
            UpdateHost.reload(root,List.of(next));
            var update=UpdateHost.offer(new InetSocketAddress("127.0.0.1",port));
            var session=new UpdatePeer("127.0.0.1",port,update.pin(),update.ticket());
            Installer.apply(migration,Installer.stage(migration,session,session.check(migration),n->{}));
            if (Files.exists(migration.resolve("minezoneauth-0.0.1.jar")) ||
                !Pack.hash(migration.resolve(next)).equals(Pack.hash(Path.of(args[1])))) throw new AssertionError();
            System.out.println("PASS: new installer replaces the previous filename with the packaged MinezoneAuth JAR");
            if (args.length == 5) PreviousUpdater.run(root, files, port, next, Path.of(args[3]), Path.of(args[4]));
            UpdateHost.reload(root,List.of(name));
            System.out.println("PASS: passthrough, TLS, token, manifest, SHA256, backup, update, recheck, tamper");
            Path pending=Installer.stage(mods,peer,needed,n->{});
            Files.copy(mods.resolve(name),mods.resolve("Копия!.JAR"));
            Installer.afterExit(pending);
            System.out.println("PENDING="+pending);
            server.close().sync();
        } finally {UpdateHost.stop(); loop.shutdownGracefully().sync();}
    }
}
