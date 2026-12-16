import com.minezone.auth.early.Pack;
import com.minezone.auth.early.UpdateHost;
import java.net.*;
import java.nio.file.*;
import java.util.List;
import java.util.ArrayList;
import java.util.jar.JarOutputStream;
import java.util.jar.JarEntry;
import javax.tools.ToolProvider;
import java.util.function.LongConsumer;

/** Optional local compatibility run. Compile trusted historical installers from local, pinned revisions. */
final class PreviousUpdater {
    static void run(Path root, Path files, int port, String auth, Path kit, Path clients) throws Exception {
        String kitName = kit.getFileName().toString();
        Files.copy(kit, files.resolve(kitName));
        var required = new ArrayList<>(List.of(auth, kitName));
        for (String id : List.of("customtabcompiler", "structurizepacksync", "journeymap_waypoint_sync", "minezone_admin_panel")) {
            String name = id + "-2.0.0.jar";
            EarlySmoke.fixture(files.resolve(name), id, "2.0.0");
            required.add(name);
        }
        var offered = new ArrayList<>(required);
        for (String map : List.of("journeymap", "xaerominimap", "xaeroworldmap")) {
            String name = map + "-2.0.0.jar";
            EarlySmoke.fixture(files.resolve(name), map, "2.0.0");
            offered.add(name);
        }
        UpdateHost.reload(root, offered);
        try (var versions = Files.list(clients)) {
            var releases = versions.filter(Files::isDirectory).sorted().toList();
            if (releases.isEmpty()) throw new AssertionError("No previous clients");
            for (Path release : releases) {
                var old = release.getFileName().toString();
                Path mods = Files.createDirectories(root.resolve("previous").resolve(old).resolve("mods"));
                Path classes = Files.createDirectory(mods.getParent().resolve("classes"));
                Path installed = mods.resolve("minezoneauth-" + old + ".jar");
                compile(release, classes, installed);
                Path personal = Files.writeString(mods.resolve("local-addon.jar"), "keep");
                Path localMap = mods.resolve("xaerominimap-1.0.0.jar");
                EarlySmoke.fixture(localMap, "xaerominimap", "1.0.0");
                String originalMap = Pack.hash(localMap);
                var offer = UpdateHost.offer(new InetSocketAddress("127.0.0.1", port));
                // Keep the entire old update package isolated, including its nested classes.
                // All other dependencies (NightConfig) are supplied by the test runtime.
                try (var loader = new URLClassLoader(new URL[]{classes.toUri().toURL()}, PreviousUpdater.class.getClassLoader()) {
                    @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        if (!name.startsWith("com.minezone.auth.early.")) return super.loadClass(name, resolve);
                        var type = findLoadedClass(name);
                        if (type == null) type = findClass(name);
                        if (resolve) resolveClass(type);
                        return type;
                    }
                }) {
                    var peer = loader.loadClass("com.minezone.auth.early.UpdatePeer");
                    var installer = loader.loadClass("com.minezone.auth.early.Installer");
                    var client = peer.getConstructor(String.class, int.class, String.class, String.class)
                            .newInstance("127.0.0.1", port, offer.pin(), offer.ticket());
                    var check = peer.getMethod("check", Path.class);
                    var needed = (List<?>) check.invoke(client, mods);
                    if (needed.size() != required.size()) throw new AssertionError("Expected six required mods only");
                    var stage = installer.getMethod("stage", Path.class, peer, List.class, LongConsumer.class)
                            .invoke(null, mods, client, needed, (LongConsumer) n -> {});
                    installer.getMethod("apply", Path.class, Path.class).invoke(null, mods, stage);
                    if (Files.exists(installed) || !"keep".equals(Files.readString(personal)))
                        throw new AssertionError(old + " left a duplicate or removed an unrelated file");
                    if (!originalMap.equals(Pack.hash(localMap))) throw new AssertionError("Unselected map replaced");
                    for (String file : required) {
                        if (!Pack.hash(files.resolve(file)).equals(Pack.hash(mods.resolve(file))))
                            throw new AssertionError(old + " installed incorrect " + file);
                    }
                    if (!((List<?>) check.invoke(client, mods)).isEmpty()) throw new AssertionError("Repeated update");
                    System.out.println("PASS: " + old + " installed six required mods, preserved optional map and rechecked");
                }
            }
        }
    }

    private static void compile(Path release, Path classes, Path installed) throws Exception {
        var args = new ArrayList<>(List.of("-proc:none", "-d", classes.toString()));
        try (var paths = Files.list(release)) {
            paths.filter(f -> f.toString().endsWith(".java")).map(Path::toString).forEach(args::add);
        }
        if (ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)) != 0)
            throw new AssertionError("Could not compile " + release);
        // Only the historical updater classes and NeoForge metadata are needed on disk.
        try (var jar = new JarOutputStream(Files.newOutputStream(installed));
             var files = Files.walk(classes)) {
            jar.putNextEntry(new JarEntry("META-INF/neoforge.mods.toml"));
            jar.write(("[[mods]]\nmodId=\"minezoneauth\"\nversion=\"" + release.getFileName()
                    + "\"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for (var path : files.filter(Files::isRegularFile).toList()) {
                jar.putNextEntry(new JarEntry(classes.relativize(path).toString().replace('\\','/')));
                Files.copy(path, jar);
            }
        }
    }
}
