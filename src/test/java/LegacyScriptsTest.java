package com.minezone.auth.client;

import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class LegacyScriptsTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private Path root, launch, update;
    private final List<String> removed = new ArrayList<>();
    private static final String LAUNCH = "@echo off\r\nchcp 65001 >nul\r\n"
            + "start \"Minezone\" /min cmd /c \"\\\"C:\\Java\\bin\\java.exe\\\" -cp \\\"test\\\" Main"
            + " >> \\\"%~dp0minezone-relaunch.log\\\" 2>&1\"\r\nexit\r\n";
    private static final String START = "start \"Minezone\" /min \"%~dp0minezone-relaunch.bat\"";
    private static final String UPDATE = """
            @echo off
            title Minezone mod updater
            chcp 65001 >nul
            timeout /t 3 /nobreak >nul
            cd /d "%~dp0"
            echo [Minezone] Applying client update...
            move /Y "mods\\.updates\\minezoneauth-1.4.3.jar" "mods\\minezoneauth-1.4.3.jar" >nul
            if errorlevel 1 goto fail
            for %%f in ("mods\\minezoneauth-*.jar") do if /i not "%%~nxf"=="minezoneauth-1.4.3.jar" del "%%f"
            move /Y "mods\\.updates\\other.jar" "mods\\other.jar" >nul
            if errorlevel 1 goto fail
            del /q "mods\\xaeroworldmap-*.jar" 2>nul
            del /q "mods\\xaerominimap-*.jar" 2>nul
            del /q "mods\\xaerolib-*.jar" 2>nul
            rd /s /q "mods\\.updates" 2>nul
            echo [Minezone] Готово! Перезапуск игры...
            timeout /t 2 /nobreak >nul
            start "Minezone" /min "%~dp0minezone-relaunch.bat"
            exit
            :fail
            echo [Minezone] Update failed. Make sure the game is closed, then run this file again.
            pause
            exit
            """;

    @Before public void setup() {
        root = temp.getRoot().toPath();
        launch = root.resolve("minezone-relaunch.bat");
        update = root.resolve("update-mods.bat");
    }

    private void clean() {
        LegacyScripts.clean(root, removed::add, name -> fail(name));
    }

    @Test public void removesBothOnlyOnce() throws Exception {
        Files.writeString(launch, LAUNCH.replace("start ", "cd /d \"C:\\My Game\"\r\nstart "));
        Files.writeString(update, UPDATE.replace("\n", "\r\n"));
        Path other = Files.writeString(root.resolve("minezone-relaunch-copy.bat"), LAUNCH);
        clean();
        clean();
        assertEquals(2, removed.size());
        assertFalse(Files.exists(launch));
        assertFalse(Files.exists(update));
        assertEquals(LAUNCH, Files.readString(other));
    }

    @Test public void handlesIndependentScriptsAndFallback() throws Exception {
        Files.writeString(launch, LAUNCH);
        clean();
        assertFalse(Files.exists(launch));
        Files.writeString(update, UPDATE.replace(START,
                "echo [Minezone] Не удалось перезапустить автоматически - открой лаунчер сам.\npause"));
        clean();
        assertFalse(Files.exists(update));
    }

    @Test public void preservesCustomAndTruncatedFiles() throws Exception {
        Files.writeString(launch, LAUNCH + "echo custom");
        Files.writeString(update, UPDATE.replace("other.jar\" >nul", "custom.jar\" >nul"));
        clean();
        assertTrue(Files.exists(launch) && Files.exists(update));
        Files.writeString(launch, "@echo off\n");
        Files.writeString(update, UPDATE.substring(0, UPDATE.indexOf(":fail")));
        clean();
        assertTrue(Files.exists(launch) && Files.exists(update));
        assertTrue(removed.isEmpty());
    }

    @Test public void ignoresDirectoriesAndOversizedFiles() throws Exception {
        Files.createDirectory(update);
        Files.writeString(launch, LAUNCH.replace("Main", "x".repeat(600000)));
        clean();
        assertTrue(Files.isDirectory(update) && Files.exists(launch));
    }

    @Test public void skipsLinks() throws Exception {
        Path target = Files.writeString(root.resolve("target"), LAUNCH);
        try {
            Files.createSymbolicLink(launch, target);
        } catch (FileSystemException | UnsupportedOperationException unavailable) {
            Assume.assumeNoException(unavailable);
        }
        clean();
        assertTrue(Files.isSymbolicLink(launch));
        assertEquals(LAUNCH, Files.readString(target));
    }
}
