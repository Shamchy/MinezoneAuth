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
        // Keep the original application argv including empty strings and paths with
        // spaces. sun.java.command is only used to verify the boundary, never parsed
        // into individual game arguments.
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
        if (main.matches("[\\w.$]+") && !main.endsWith(".jar")) {
            for (int i = 1; i < raw.size(); i++) {
                if (!raw.get(i).equals(main)) continue;
                var args = raw.subList(i, raw.size());
                if (!String.join(" ", args).equals(app)) continue;
                // The launcher may remove the VM options @file when Minecraft exits.
                // Reuse Java's expanded arguments, never the temporary file.
                var resolved = new ArrayList<String>();
                resolved.add(raw.getFirst());
                resolved.addAll(vm);
                resolved.add("-cp");
                resolved.add(System.getProperty("java.class.path"));
                if (theseus) {
                    if (args.size() < 3 || !args.get(1).matches("[\\w.$]+")) return List.of();
                    resolved.addAll(args.subList(1, args.size()));
                } else resolved.addAll(args);
                return List.copyOf(resolved);
            }
        }
        // Keep nonstandard -jar and module launches intact.
        if (theseus || raw.size() < 2 || raw.stream().anyMatch(a -> a.startsWith("@"))) return List.of();
        return List.copyOf(raw);
    }
}
