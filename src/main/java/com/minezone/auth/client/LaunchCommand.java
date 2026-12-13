package com.minezone.auth.client;

import com.sun.jna.NativeLibrary;
import com.sun.jna.platform.win32.Shell32Util;
import java.io.File;
import java.nio.file.*;
import java.util.*;

public final class LaunchCommand {
    private LaunchCommand() {}

    // Never log or persist the command. Game arguments can contain session credentials.
    public static List<String> current() {
        try {
            var info = ProcessHandle.current().info();
            Path executable = Path.of(info.command().orElseThrow());
            if (!Files.isRegularFile(executable) ||
                    !executable.getFileName().toString().matches("(?i)javaw?(\\.exe)?")) return List.of();
            var command = new ArrayList<String>();
            command.add(executable.toString());
            if (File.separatorChar == '\\') {
                var raw = NativeLibrary.getInstance("kernel32").getFunction("GetCommandLineW")
                        .invokePointer(new Object[0]).getWideString(0);
                String[] args = Shell32Util.CommandLineToArgv(raw);
                command.addAll(Arrays.asList(args).subList(1,args.length));
            } else if (System.getProperty("os.name").equalsIgnoreCase("Linux")) {
                // Read the complete argv, including empty arguments, without a shell.
                String raw = Files.readString(Path.of("/proc/self/cmdline"),
                        java.nio.charset.Charset.defaultCharset());
                if (!raw.endsWith("\0")) return List.of();
                String[] args = raw.split("\0", -1);
                command.addAll(Arrays.asList(args).subList(1, args.length - 1));
            } else if (System.getProperty("os.name").equalsIgnoreCase("Mac OS X")) {
                // ProcessHandle can omit argv for long launcher commands on macOS.
                var system = NativeLibrary.getInstance("System");
                int count = system.getFunction("_NSGetArgc").invokePointer(new Object[0]).getInt(0);
                if (count < 2 || count > 16384) return List.of();
                var argv = system.getFunction("_NSGetArgv").invokePointer(new Object[0]).getPointer(0);
                command.addAll(Arrays.asList(argv.getStringArray(0, count)).subList(1, count));
            } else {
                command.addAll(Arrays.asList(info.arguments().orElseThrow()));
            }
            return resolve(command);
        } catch (java.io.IOException | RuntimeException | LinkageError unavailable) {
            return List.of();
        }
    }

    private static List<String> resolve(List<String> raw) {
        var vm = new ArrayList<>(java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments());
        // Prefer the launcher's exact argv, including empty strings and paths with spaces.
        String app = System.getProperty("sun.java.command", "");
        String main = app.split(" ", 2)[0];
        boolean theseus = main.equals("com.modrinth.theseus.MinecraftLaunch");
        if (theseus) {
            // The first launch waits for a one-shot IPC message from the Modrinth app.
            // Reuse the game's own entry point, keeping unrelated options intact.
            vm.removeIf(s -> s.startsWith("-Dmodrinth.internal.ipc.") ||
                    s.matches("(?i)-javaagent:(?:.*[/\\\\])?theseus(?:[-_.][a-z0-9]+)*\\.jar(?:=.*)?"));
        }
        if (vm.stream().anyMatch(a -> a.startsWith("-agentlib:jdwp") || a.startsWith("-javaagent:")))
            return List.of();
        // Sodium's Windows NVIDIA workaround can replace the entire OS command line
        // with "net.caffeinemc.sodium / net.minecraft.client.main.Main /".
        // Never feed that placeholder to java as an application class.
        boolean placeholder = raw.size() == 4 && raw.subList(1, 4)
                .equals(List.of("/", "net.minecraft.client.main.Main", "/"));
        if (placeholder || (theseus && !raw.contains(main))) {
            var game = recoverGame(app, System.getProperty("modrinth.process.args"));
            if (game.isEmpty()) return List.of();
            return assemble(raw.getFirst(), vm, game);
        }
        if (main.matches("[\\w.$]+") && !main.endsWith(".jar")) {
            for (int i = 1; i < raw.size(); i++) {
                if (!raw.get(i).equals(main)) continue;
                var args = raw.subList(i, raw.size());
                if (!String.join(" ", args).equals(app)) continue;
                // The launcher may remove the VM options @file when Minecraft exits.
                // Reuse Java's expanded arguments, never the temporary file.
                if (theseus && (args.size() < 3 || !args.get(1).matches("[\\w.$]+"))) return List.of();
                return assemble(raw.getFirst(), vm, theseus ? args.subList(1, args.size()) : args);
            }
        }
        // Keep nonstandard -jar and module launches intact.
        if (theseus || raw.size() < 2 || raw.stream().anyMatch(a -> a.startsWith("@"))) return List.of();
        return List.copyOf(raw);
    }

    private static List<String> assemble(String executable, List<String> vm, List<String> game) {
        var resolved = new ArrayList<String>();
        resolved.add(executable);
        resolved.addAll(vm);
        resolved.add("-cp");
        resolved.add(System.getProperty("java.class.path"));
        resolved.addAll(game);
        return List.copyOf(resolved);
    }

    private static final String BOOT = "cpw.mods.bootstraplauncher.BootstrapLauncher";
    private static final String WRAPPER = "com.modrinth.theseus.MinecraftLaunch ";

    // Only reconstruct known NeoForge game options. Never split paths at single spaces
    // or interpret the result as shell syntax. Reject unknown or ambiguous options.
    static List<String> recoverGame(String app, String theseusArgs) {
        boolean wrapped = app.startsWith(WRAPPER);
        String prefix = (wrapped ? WRAPPER : "") + BOOT + " ";
        if (!app.startsWith(prefix)) return List.of();
        String tail = app.substring(prefix.length());
        var game = new ArrayList<String>();
        game.add(BOOT);
        if (wrapped && theseusArgs != null) {
            var args = theseusArgs.split("\u001f", -1);
            if (!String.join(" ", args).equals(tail)) return List.of();
            game.addAll(Arrays.asList(args));
        } else {
            var flags = Set.of("--demo", "--fullscreen", "--disableMultiplayer", "--disableChat");
            var options = Set.of("--username", "--version", "--gameDir", "--assetsDir", "--assetIndex",
                    "--uuid", "--accessToken", "--clientId", "--xuid", "--userType", "--versionType",
                    "--width", "--height", "--quickPlayPath", "--quickPlaySingleplayer", "--quickPlayMultiplayer",
                    "--quickPlayRealms", "--userProperties", "--profileProperties", "--resourcePackDir",
                    "--fml.neoForgeVersion", "--fml.fmlVersion", "--fml.mcVersion", "--fml.neoFormVersion",
                    "--launchTarget", "--server", "--port", "--fullscreenWidth", "--fullscreenHeight");
            var seen = new HashSet<String>();
            for (String field : tail.split(" (?=--)", -1)) {
                String[] pair = field.split(" ", 2);
                if (!seen.add(pair[0])) return List.of();
                if (pair.length == 1 && flags.contains(pair[0])) game.add(pair[0]);
                else if (pair.length == 2 && options.contains(pair[0])) {
                    game.add(pair[0]);
                    game.add(pair[1]);
                } else return List.of();
            }
        }
        int target = game.indexOf("--launchTarget");
        if (target < 1 || target + 1 >= game.size() || !"forgeclient".equals(game.get(target + 1))
                || !game.contains("--gameDir") || !game.contains("--accessToken")) return List.of();
        return List.copyOf(game);
    }
}
