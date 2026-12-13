package com.minezone.auth.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;

/** Recognize only the two scripts emitted by ClientUpdates.writeBat in 1.3.5/6.
 * The launch line may contain credentials. Never execute, copy or log it. */
final class LegacyScripts {
    private static final String RELAUNCH = "minezone-relaunch.bat";
    private static final String UPDATE = "update-mods.bat";
    private static final int LIMIT = 512 * 1024;
    private LegacyScripts() {}

    static void clean(Path root, Consumer<String> removed, Consumer<String> failed) {
        for (String name : List.of(RELAUNCH, UPDATE)) {
            Path file = root.resolve(name);
            try {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                byte[] bytes;
                try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                    bytes = in.readNBytes(LIMIT + 1);
                }
                if (bytes.length > LIMIT) continue;
                var lines = new String(bytes, StandardCharsets.UTF_8).lines().toList();
                if (name.equals(RELAUNCH) ? relaunch(lines) : updater(lines)) {
                    if (Files.deleteIfExists(file)) removed.accept(name);
                }
            } catch (IOException | SecurityException | UnsupportedOperationException ex) {
                failed.accept(name);
            }
        }
    }

    private static boolean relaunch(List<String> lines) {
        int n = lines.size();
        if (n != 4 && n != 5) return false;
        if (n == 5 && !(lines.get(2).startsWith("cd /d \"") && lines.get(2).endsWith("\""))) return false;
        String cmd = lines.get(n - 2);
        return lines.get(0).equals("@echo off") && lines.get(1).equals("chcp 65001 >nul")
                && cmd.startsWith("start \"Minezone\" /min cmd /c \"\\\"")
                && cmd.contains("\\bin\\java.exe\\\" ") && cmd.contains(" -cp \\\"")
                && cmd.endsWith(" >> \\\"%~dp0minezone-relaunch.log\\\" 2>&1\"")
                && lines.getLast().equals("exit");
    }

    private static boolean updater(List<String> lines) {
        var q = new ArrayDeque<>(lines);
        if (!take(q, "@echo off", "title Minezone mod updater", "chcp 65001 >nul",
                "timeout /t 3 /nobreak >nul", "cd /d \"%~dp0\"",
                "echo [Minezone] Applying client update...")) return false;
        String prefix = "move /Y \"mods\\.updates\\";
        while (!q.isEmpty() && q.peek().startsWith(prefix)) {
            String move = q.remove();
            int end = move.indexOf('"', prefix.length());
            if (end <= prefix.length()) return false;
            String name = move.substring(prefix.length(), end);
            if (!move.equals(prefix + name + "\" \"mods\\" + name + "\" >nul")
                    || !take(q, "if errorlevel 1 goto fail")) return false;
            if (name.startsWith("minezoneauth-") && !take(q,
                    "for %%f in (\"mods\\minezoneauth-*.jar\") do if /i not \"%%~nxf\"==\"" + name + "\" del \"%%f\""))
                return false;
        }
        if (!take(q, "del /q \"mods\\xaeroworldmap-*.jar\" 2>nul",
                "del /q \"mods\\xaerominimap-*.jar\" 2>nul", "del /q \"mods\\xaerolib-*.jar\" 2>nul",
                "rd /s /q \"mods\\.updates\" 2>nul", "echo [Minezone] Готово! Перезапуск игры...",
                "timeout /t 2 /nobreak >nul")) return false;
        if (!q.isEmpty() && q.peek().equals("start \"Minezone\" /min \"%~dp0minezone-relaunch.bat\"")) q.remove();
        else if (!take(q, "echo [Minezone] Не удалось перезапустить автоматически - открой лаунчер сам.", "pause"))
            return false;
        return take(q, "exit", ":fail",
                "echo [Minezone] Update failed. Make sure the game is closed, then run this file again.",
                "pause", "exit") && q.isEmpty();
    }

    private static boolean take(Deque<String> q, String... expected) {
        for (String line : expected) if (!line.equals(q.poll())) return false;
        return true;
    }
}
