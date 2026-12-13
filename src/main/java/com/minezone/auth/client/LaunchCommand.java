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
            if (command.size()<2 || command.stream().anyMatch(a -> a.startsWith("@") ||
                    a.startsWith("-agentlib:jdwp") || a.startsWith("-javaagent:"))) return List.of();
            return List.copyOf(command);
        } catch (java.io.IOException | RuntimeException | LinkageError unavailable) {
            return List.of();
        }
    }
}
