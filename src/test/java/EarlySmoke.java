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
    static void hotReplacement(Path root, int port) throws Exception {
        Path config = Files.createDirectory(root.resolve("hot"));
        for (String file : List.of("host.properties", "host.p12"))
            Files.copy(root.resolve(file), config.resolve(file));
        Path dir = Files.createDirectory(config.resolve("client-updates"));
        Path old = dir.resolve("sync-0.8.0.jar"), next = dir.resolve("sync-0.9.0.jar");
        fixture(old, "sync", "0.8.0");
        var address = new InetSocketAddress("127.0.0.1", port);
        var published = new java.util.concurrent.LinkedBlockingQueue<List<String>>();
        UpdateHost.watch(config, (directory, names) -> published.add(names));
        if (!published.remove().equals(List.of("sync-0.8.0.jar"))) throw new AssertionError("Startup list");
        var login = UpdateHost.offer(address);
        var oldPeer = new UpdatePeer("127.0.0.1", port, login.pin(), login.ticket());
        Path lock = Files.createDirectory(config.resolve("updates-info.json.deploy-lock"));
        Files.delete(old);
        fixture(next, "sync", "0.9.0");
        if (published.poll(2500, java.util.concurrent.TimeUnit.MILLISECONDS) != null)
            throw new AssertionError("Exposed an uncommitted deployment");
        Files.delete(lock);
        if (!List.of("sync-0.9.0.jar").equals(published.poll(8, java.util.concurrent.TimeUnit.SECONDS)))
            throw new AssertionError("Replacement was not published");
        UUID legacy = UUID.randomUUID();
        var fresh = UpdateHost.loginOffers(address, legacy, "LegacyTLS").required();
        var newPeer = new UpdatePeer("127.0.0.1", port, fresh.pin(), fresh.ticket());
        if (!Arrays.equals(login.index(), oldPeer.manifest()) || !Arrays.equals(fresh.index(), newPeer.manifest()))
            throw new AssertionError("Ticket lost its catalog");
        var oldEntry = Pack.decode(login.index()).getFirst();
        var newEntry = Pack.decode(fresh.index()).getFirst();
        if (oldEntry.hash().equals(newEntry.hash()) || !newEntry.hash().equals(Pack.hash(next)))
            throw new AssertionError("Wrong content after hot replacement");
        var stage = Files.createDirectory(config.resolve("download"));
        if (!SyncTracker.list("LegacyTLS", System.currentTimeMillis()).isEmpty())
            throw new AssertionError("Manifest request counted as an update");
        oldPeer.download(oldEntry, stage, n -> {});
        newPeer.download(newEntry, stage, n -> {});
        Files.writeString(next, "incomplete");
        if (published.poll(2500, java.util.concurrent.TimeUnit.MILLISECONDS) != null)
            throw new AssertionError("Damaged archive was published");
        var retained = UpdateHost.offer(address);
        if (!Arrays.equals(fresh.index(), retained.index())) throw new AssertionError("Lost last good catalog");
        newPeer.download(newEntry, Files.createDirectory(config.resolve("retry")), n -> {});
        var again = UpdateHost.loginOffers(address, legacy, "LegacyTLS").required();
        var againPeer = new UpdatePeer("127.0.0.1", port, again.pin(), again.ticket());
        againPeer.download(newEntry, Files.createDirectory(config.resolve("second-login")), n -> {});
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        while (true) {
            var rows = SyncTracker.list("LegacyTLS", System.currentTimeMillis());
            if (rows.contains(newEntry.name()) && rows.getFirst().contains("попыток 2")) break;
            if (System.nanoTime() > deadline) throw new AssertionError("Expected two tickets, three transfers: " + rows);
            Thread.sleep(10);
        }
        SyncTracker.begin(legacy, "LegacyTLS", SyncReport.CLEAN, System.currentTimeMillis());
        if (!SyncTracker.list("LegacyTLS", System.currentTimeMillis()).isEmpty())
            throw new AssertionError("Verified login did not resolve old downloads");
        System.out.println("PASS: live catalog, deployment lock, old and new TLS tickets, damaged replacement");
    }

    static void fixture(Path path, String id, String version) throws Exception {
        try (var jar = new java.util.jar.JarOutputStream(Files.newOutputStream(path))) {
            jar.putNextEntry(new java.util.jar.JarEntry("META-INF/neoforge.mods.toml"));
            jar.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"" + version + "\"\n")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static void checkOptionalCatalog(Path root, String mandatory, int port) throws Exception {
        String optional = "journeymap-test.jar";
        var files = root.resolve("client-updates");
        fixture(files.resolve(optional), "journeymap", "1.0");
        UpdateHost.reload(root, List.of(optional, mandatory));
        var offers = UpdateHost.loginOffers(new InetSocketAddress("127.0.0.1", port));
        var required = offers.required();
        if (offers.optional() == null) throw new AssertionError("Optional query omitted");
        var old = new UpdatePeer("127.0.0.1", port, required.pin(), required.ticket());
        var mandatoryFiles = Pack.decode(required.index());
        if (!mandatoryFiles.stream().map(Pack.Entry::name).toList().equals(List.of(mandatory))
                || !Arrays.equals(required.index(), old.manifest()))
            throw new AssertionError("Legacy clients see optional mods as required");

        var buf = new net.minecraft.network.FriendlyByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            var codec = net.minecraft.network.protocol.login.ClientboundCustomQueryPacket.STREAM_CODEC;
            codec.encode(buf, new net.minecraft.network.protocol.login.ClientboundCustomQueryPacket(41, offers.optional()));
            buf.markReaderIndex();
            var vanilla = codec.decode(buf);
            if (vanilla.transactionId() != 41 || !vanilla.payload().id().equals(OptionalOffer.ID) || buf.isReadable())
                throw new AssertionError("Legacy query reader could not skip optional catalog");
            buf.resetReaderIndex();
            if (buf.readVarInt() != 41 || !buf.readResourceLocation().equals(OptionalOffer.ID))
                throw new AssertionError("Wrong optional query");
            var catalog = OptionalMods.decode(OptionalOffer.read(buf).data());
            if (!Arrays.equals(offers.optional().data(), old.optionalManifest())
                    || catalog.items().size() != 1 || !catalog.items().getFirst().file().name().equals(optional))
                throw new AssertionError("Login and TLS catalogs differ");
            var entry = catalog.items().getFirst().file();
            var stage = Files.createTempDirectory(root, "optional-download");
            old.download(entry, stage, n -> {});
            if (!Pack.hash(stage.resolve(optional)).equals(entry.hash()))
                throw new AssertionError("Selected optional file unavailable");
            Path profile = Files.createTempDirectory(root, "map-swap");
            Path mods = Files.createDirectory(profile.resolve("mods"));
            Path mini = mods.resolve("renamed.jar");
            fixture(mini, "xaerominimap", "1.0");
            String miniHash = Pack.hash(mini);
            var removals = ModInventory.mapRemovals(mods, Set.of("xaerominimap"));
            var swap = Installer.stage(mods, old, List.of(entry), List.of(entry), n -> {}, removals);
            if (!Files.exists(mini)) throw new AssertionError("Map removed before installation");
            Installer.apply(mods, swap);
            if (Files.exists(mini) || !Pack.hash(swap.resolve("backup/renamed.jar")).equals(miniHash)
                    || !Pack.hash(mods.resolve(optional)).equals(entry.hash()))
                throw new AssertionError("Map swap did not preserve the old JAR");
            if (UpdateHost.acceptReport(required, UUID.randomUUID(), "OptionalTester", SyncReport.UPDATE))
                throw new AssertionError("Optional discrepancy did not start an update");
            var mask = new BitSet();
            // Report indices follow required entries even when the host listed the optional file first.
            mask.set(mandatoryFiles.size());
            old.reportMissing(mask);
            var report = SyncTracker.list("OptionalTester", System.currentTimeMillis());
            if (!report.contains(optional) || report.contains(mandatory))
                throw new AssertionError("Wrong selected file in optional update report");
        } finally {
            buf.release();
        }
        System.out.println("PASS: optional catalog, legacy manifest, TLS download and report");
    }

    private static void checkExtraCatalog(Path root, String mandatory, int port) throws Exception {
        var dir = root.resolve("client-updates");
        fixture(dir.resolve("appleskin-test.jar"), "appleskin", "1");
        fixture(dir.resolve("mousetweaks-test.jar"), "mousetweaks", "1");
        UpdateHost.reload(root, List.of("appleskin-test.jar", mandatory, "mousetweaks-test.jar"));
        var offers = UpdateHost.loginOffers(new InetSocketAddress("127.0.0.1", port));
        var required = offers.required();
        var peer = new UpdatePeer("127.0.0.1", port, required.pin(), required.ticket());
        var catalog = OptionalMods.decode(peer.optionalManifest());
        if (!Arrays.equals(offers.optional().data(), peer.optionalManifest())
                || catalog.items().size() != 2 || Pack.decode(peer.manifest()).size() != 1)
            throw new AssertionError("Mixed server catalog differs from login");
        var profile = Files.createTempDirectory(root, "extra-choice");
        var mods = Files.createDirectory(profile.resolve("mods"));
        var choice = new ModChoices(catalog, Set.of("appleskin"), false);
        var install = choice.managed(List.of());
        var stage = Installer.stage(mods, peer, install, install, n -> {});
        Installer.apply(mods, stage);
        if (!Files.exists(mods.resolve("appleskin-test.jar")) || Files.exists(mods.resolve("mousetweaks-test.jar")))
            throw new AssertionError("Optional choice was ignored");
        var removals = ModInventory.optionalRemovals(mods, catalog, choice.selected());
        var backup = Installer.stage(mods, peer, List.of(), List.of(), n -> {}, removals);
        if (!Files.exists(mods.resolve("appleskin-test.jar"))) throw new AssertionError("Moved before exit");
        Installer.apply(mods, backup);
        if (!Files.exists(backup.resolve("backup/appleskin-test.jar")) || Files.exists(mods.resolve("appleskin-test.jar")))
            throw new AssertionError("Selected file was not backed up");
        System.out.println("PASS: server optional extras, TLS selection, decline and confirmed backup");
    }

    private static void checkLauncher(Path root, String jar, String next, String version, int port) throws Exception {
        Path profile = Files.createDirectory(root.resolve(version));
        Path mods = Files.createDirectory(profile.resolve("mods"));
        Path config = Files.createDirectories(profile.resolve("config/minezoneauth"));
        Files.copy(root.resolve("config/minezoneauth/servers.properties"), config.resolve("servers.properties"));
        Path old = mods.resolve("minezoneauth-" + version + ".jar");
        fixture(old, "minezoneauth", version);
        String oldHash = Pack.hash(old);
        Map<Path, String> unrelated = new HashMap<>();
        for (String id : List.of("xaeroworldmap", "xaerominimap", "xaerolib")) {
            Path path = mods.resolve(id + "-1.0.jar");
            fixture(path, id, "1.0");
            unrelated.put(path, Pack.hash(path));
        }
        var preload = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", Path.of(jar).toAbsolutePath().toString(), Installer.class.getName(), "preload",
                "127.0.0.1", Integer.toString(port)).directory(profile.toFile()).inheritIO();
        for (int attempt = 0; attempt < 2; attempt++) {
            if (preload.start().waitFor() != 0 || Files.exists(old)
                    || !Pack.hash(mods.resolve(next)).equals(Pack.hash(Path.of(jar))))
                throw new AssertionError("Launcher migration failed for " + version);
            for (var entry : unrelated.entrySet())
                if (!Pack.hash(entry.getKey()).equals(entry.getValue())) throw new AssertionError("Xaero changed");
            try (var paths = Files.walk(profile)) {
                var copies = paths.filter(path -> path.endsWith(Path.of("backup").resolve(old.getFileName()))).toList();
                if (copies.size() != 1 || !Pack.hash(copies.getFirst()).equals(oldHash))
                    throw new AssertionError("Missing or repeated backup for " + version);
            }
        }
        System.out.println("PASS: launcher preload with " + version + " metadata, backup, Xaero and recheck");
    }

    // Only the packaged mod and test classes go on this child's classpath.
    public static final class InterruptedClient {
        public static void main(String[] args) throws Exception {
            Path game = Path.of(args[0]);
            var peer = new UpdatePeer("127.0.0.1", Integer.parseInt(args[1]), args[2], "ab".repeat(32));
            Path mods = game.resolve("mods");
            Installer.stage(mods, peer, peer.check(mods), n -> {
                try {
                    Files.createFile(game.resolve("receiving"));
                    System.in.read();
                    throw new AssertionError("Expected forced exit");
                } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            });
        }
    }

    static void crashDuringDownload(Path root, String jar, int port, String pin) throws Exception {
        Path game = Files.createDirectory(root.resolve("crash"));
        Path mods = Files.createDirectory(game.resolve("mods"));
        Path user = Files.writeString(mods.resolve("notes.txt"), "untouched");
        String cp = Path.of(jar).toAbsolutePath() + java.io.File.pathSeparator
                + Path.of(EarlySmoke.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", cp, InterruptedClient.class.getName(), game.toString(), Integer.toString(port), pin)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        Path stage;
        try {
            for (int i = 0; i < 400 && child.isAlive() && !Files.exists(game.resolve("receiving")); i++)
                Thread.sleep(50);
            if (!Files.exists(game.resolve("receiving"))) throw new AssertionError("Child never received data");
            try (var dirs = Files.newDirectoryStream(game, ".minezone-stage-*")) {
                stage = dirs.iterator().next();
            }
            Path part = stage.resolve("custom-tab-compiler-0.4.1.jar.part");
            long downloaded = Files.size(part);
            BackupRetention.maintain(game);
            if (downloaded == 0 || Files.size(part) != downloaded) throw new AssertionError("Changed active operation");
        } finally {
            child.destroyForcibly();
            if (!child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("Child stuck");
        }
        BackupRetention.maintain(game);
        BackupRetention.maintain(game);
        if (Files.exists(stage) || !Files.readString(user).equals("untouched"))
            throw new AssertionError("Aborted download survived restart or changed installed files");
        System.out.println("PASS: killed active TLS download in packaged JVM, recovered twice");
    }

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
            crashDuringDownload(root, args[1], port, pin);
            var needed=peer.check(mods);
            if(needed.size()!=1) throw new AssertionError();
            for(var bad : List.of(new UpdatePeer("127.0.0.1",port,"cd".repeat(32),token),
                    new UpdatePeer("127.0.0.1",port,pin,"00".repeat(32)))) {
                try { bad.check(mods);throw new AssertionError(); } catch(java.io.IOException expected) {}
            }
            Path old=Files.copy(Path.of(args[0]),mods.resolve("custom-tab-compiler-0.4.0.jar"));
            Path interrupted = Files.createDirectory(root.resolve("interrupted"));
            Path active = Files.createDirectory(interrupted.resolve("mods"));
            Path preserved = Files.copy(old, active.resolve(old.getFileName()));
            try {
                Installer.stage(active, autoPeer, needed, n -> { throw new java.util.concurrent.CancellationException(); });
                throw new AssertionError("Cancellation ignored");
            } catch (java.util.concurrent.CancellationException expected) {
                try (var dirs = Files.list(interrupted)) {
                    if (!dirs.toList().equals(List.of(active)) || Files.mismatch(old, preserved) != -1)
                        throw new AssertionError("Interrupted transfer changed the profile or left partial downloads");
                }
            }
            Path stage=Installer.stage(mods,autoPeer,needed,n->{});
            System.out.println("PASS: interrupted download cleanup and retry");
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
            String versionName = next.substring("minezoneauth-".length()).replaceFirst("(-all)?\\.jar$", "");
            if (!ServerManifest.isCurrentAuth(files.resolve(next), versionName)
                    || ServerManifest.isCurrentAuth(files.resolve(next), "0.1.0"))
                throw new AssertionError("Unexpected legacy upgrade selection");
            var stableName = root.resolve("minezoneauth-" + versionName + ".jar");
            Files.copy(Path.of(args[2]), stableName);
            if (ServerManifest.isCurrentAuth(stableName, versionName))
                throw new AssertionError("Thin JAR accepted");
            Files.copy(files.resolve(next), stableName, StandardCopyOption.REPLACE_EXISTING);
            if (!ServerManifest.isCurrentAuth(stableName, versionName))
                throw new AssertionError("Full release JAR not accepted");
            System.out.println("PASS: legacy selection requires the current full Auth JAR");
            UpdateHost.reload(root,List.of(next));
            var update=UpdateHost.offer(new InetSocketAddress("127.0.0.1",port));
            var session=new UpdatePeer("127.0.0.1",port,update.pin(),update.ticket());
            Installer.apply(migration,Installer.stage(migration,session,session.check(migration),n->{}));
            if (Files.exists(migration.resolve("minezoneauth-0.0.1.jar")) ||
                !Pack.hash(migration.resolve(next)).equals(Pack.hash(Path.of(args[1])))) throw new AssertionError();
            System.out.println("PASS: new installer replaces the previous filename with the packaged MinezoneAuth JAR");
            for (String version : List.of("1.3.5", "1.3.6"))
                checkLauncher(root, args[1], next, version, port);
            if (args.length == 5) PreviousUpdater.run(root, files, port, next, Path.of(args[3]), Path.of(args[4]));
            checkOptionalCatalog(root, name, port);
            checkExtraCatalog(root, name, port);
            hotReplacement(root, port);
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
