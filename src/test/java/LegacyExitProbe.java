import com.minezone.auth.early.Installer;
import com.minezone.auth.early.Pack;

import java.io.File;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Opt-in reproduction. Run only on a Unix test host, using the published 1.5.2 JAR. */
public final class LegacyExitProbe {
    private static final String RELEASE_SHA = "f64e417fb25c6488f08bff36b8a54bb16ff107b50ab18a11bb6e5f4cd5169c31";
    private static final String JAVA = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    private static final String STAGE = ".minezone-stage-probe";

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("restarted")) {
            Files.createFile(Path.of("restarted"));
            return;
        }
        if (args.length == 5 && args[0].equals("game")) {
            game(Path.of(args[1]), Path.of(args[2]), Boolean.parseBoolean(args[3]), Boolean.parseBoolean(args[4]));
            return;
        }
        if (args.length != 2 || File.separatorChar != '/')
            throw new IllegalArgumentException("Expected 1.5.2 release and current full JAR on Unix");
        var old = Path.of(args[0]).toRealPath();
        var current = Path.of(args[1]).toRealPath();
        if (!RELEASE_SHA.equals(Pack.hash(old))) throw new AssertionError("Wrong 1.5.2 artifact");
        var classes = Path.of(LegacyExitProbe.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        for (boolean timer : List.of(false, true)) {
            for (boolean hup : List.of(false, true)) {
                for (Path runtime : List.of(old, current)) {
                    var root = Files.createTempDirectory("mz-exit-").toRealPath();
                    var process = new ProcessBuilder(JAVA, "-cp", runtime + File.pathSeparator + classes,
                            LegacyExitProbe.class.getName(), "game", old.toString(), current.toString(),
                            String.valueOf(timer), String.valueOf(hup))
                            .directory(root.toFile()).inheritIO().start();
                    if (!process.waitFor(45, TimeUnit.SECONDS) || process.exitValue() != 0)
                        throw new AssertionError("Game process failed: " + root);
                    var stage = root.resolve(STAGE);
                    var log = stage.resolve("install.log");
                    var installed = root.resolve("mods").resolve(current.getFileName());
                    var original = root.resolve("mods").resolve(old.getFileName());
                    boolean expectedFailure = runtime.equals(old) && hup;
                    if (expectedFailure) {
                        if (!Files.readString(root.resolve("exit")).equals("129") || Files.size(log) != 0
                                || !RELEASE_SHA.equals(Pack.hash(original)) || Files.exists(installed)
                                || Files.exists(root.resolve("restarted")))
                            throw new AssertionError("Expected 1.5.2 to stop before applying: " + root);
                    } else {
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
                        while (!Files.readString(log).contains("Minezone update complete")) {
                            if (System.nanoTime() >= deadline) throw new AssertionError("Check " + log);
                            Thread.sleep(50);
                        }
                        if (Files.exists(original) || !Pack.hash(current).equals(Pack.hash(installed))
                                || !RELEASE_SHA.equals(Pack.hash(stage.resolve("backup").resolve(old.getFileName())))
                                || timer != Files.exists(root.resolve("restarted")))
                            throw new AssertionError("Installation or relaunch mismatch: " + root);
                    }
                    System.out.printf("%s timer=%s HUP=%s %s%n", runtime.getFileName(), timer, hup,
                            expectedFailure ? "reproduced exit 129" : "installed");
                    try (var files = Files.walk(root)) {
                        for (var path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
                    }
                }
            }
        }
    }

    private static void game(Path old, Path current, boolean timer, boolean hup) throws Exception {
        var stage = Files.createDirectory(Path.of(STAGE).toAbsolutePath());
        var mods = Files.createDirectory(Path.of("mods"));
        var original = Files.copy(old, mods.resolve(old.getFileName()));
        var update = Files.copy(current, stage.resolve(current.getFileName()));
        // The two installers use the same wire format for a regular JAR backup.
        Files.write(stage.resolve("move"), plan(original));
        Files.write(stage.resolve("index"), plan(update));
        Files.write(stage.resolve("keep"), Pack.encode(List.of()));
        var helper = Installer.prepare(stage);
        if (timer) {
            Thread.sleep(7000);
            Installer.requestRestart(helper, List.of(JAVA, "-cp", System.getProperty("java.class.path"),
                    LegacyExitProbe.class.getName(), "restarted"));
        } else {
            helper.getOutputStream().close();
        }
        if (hup) {
            // Deliver to the isolated helper only, never the terminal's whole process group.
            if (!helper.isAlive() || new ProcessBuilder("/bin/kill", "-HUP", Long.toString(helper.pid()))
                    .start().waitFor() != 0) throw new AssertionError("Cannot simulate hangup");
            if (helper.waitFor(2, TimeUnit.SECONDS))
                Files.writeString(Path.of("exit"), Integer.toString(helper.exitValue()));
        }
    }

    private static byte[] plan(Path file) throws Exception {
        return Pack.encode(List.of(new Pack.Entry(file.getFileName().toString(), Files.size(file), Pack.hash(file))));
    }
}
