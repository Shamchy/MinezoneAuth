package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * АВТООБНОВЛЕНИЕ КЛИЕНТА — КЛИЕНТСКАЯ ЧАСТЬ.
 * Сверяет файлы в mods/ с манифестом сервера, скачивает недостающее через
 * игровое соединение в mods/.updates/ и готовит update-mods.bat, который
 * после выхода из игры заменяет файлы и запускает игру заново.
 * Парная серверная часть — {@code com.minezone.auth.ServerUpdates}.
 */
public final class ClientUpdates {
    private static List<AuthPayloads.FileEntry> manifest = List.of();
    private static String serverVersion = "";
    private static final List<AuthPayloads.FileEntry> needed = new ArrayList<>();
    private static final Map<String, ByteArrayOutputStream> incoming = new HashMap<>();
    private static boolean downloading = false;
    private static boolean batReady = false;
    private static boolean hookRegistered = false;
    private static int requestIndex = 0;
    public static long downloadedBytes = 0;
    public static long totalBytes = 0;

    // Команда запуска игры — чтобы после замены файлов перезапустить её без участия игрока
    private static String launchMain = "";
    private static String launchCp = "";
    private static String javaHome = "";
    private static String launchDir = "";
    private static List<String> jvmArgs = List.of();
    private static boolean launchCaptured = false;

    // Обратный отсчёт до автоперезапуска (-1 — не активен)
    public static int restartTicks = -1;

    // Описания файлов обновления (приходят от сервера по запросу)
    private static final Map<String, AuthPayloads.InfoEntry> infos = new HashMap<>();

    private ClientUpdates() {
    }

    public static String infoTitle(String name) {
        AuthPayloads.InfoEntry e = infos.get(name);
        return e == null || e.title().isEmpty() ? name : e.title();
    }

    public static String infoDesc(String name) {
        AuthPayloads.InfoEntry e = infos.get(name);
        return e == null ? "" : e.desc();
    }

    /** Сервер прислал описания файлов — обновляем окно, если оно открыто. */
    public static void handleInfoList(AuthPayloads.InfoList list) {
        infos.clear();
        for (AuthPayloads.InfoEntry e : list.entries()) {
            infos.put(e.name(), e);
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof UpdateScreen) {
            mc.execute(() -> mc.setScreen(new UpdateScreen()));
        }
    }

    public static String serverVersion() {
        return serverVersion;
    }

    public static String ownVersion() {
        return ModList.get().getModContainerById(MinezoneAuth.MODID)
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse("?");
    }

    public static List<AuthPayloads.FileEntry> needed() {
        return needed;
    }

    public static boolean isDownloading() {
        return downloading;
    }

    public static boolean isBatReady() {
        return batReady;
    }

    public static void handleFileList(AuthPayloads.FileList list) {
        manifest = list.entries();
        serverVersion = list.serverVersion();
        needed.clear();
        Path modsDir = FMLPaths.MODSDIR.get();
        for (AuthPayloads.FileEntry e : manifest) {
            boolean ok = false;
            try {
                Path f = modsDir.resolve(e.name());
                if (Files.exists(f)) {
                    ok = sha1Hex(Files.readAllBytes(f)).equalsIgnoreCase(e.sha1());
                }
            } catch (IOException ignored) {
            }
            if (!ok) {
                needed.add(e);
            }
        }
        Minecraft mc = Minecraft.getInstance();
        if (!needed.isEmpty()) {
            captureLaunch();
            // Просим описания модов (старые серверы просто проигнорируют — пакет опциональный)
            PacketDistributor.sendToServer(new AuthPayloads.InfoRequest(true));
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal("§6[Minezone] §fТребуется обновление клиента (§e"
                        + needed.size() + "§f файл(а)). Без него играть на сервере нельзя."), false);
            }
            // Обязательный гейт: незакрываемое окно, пока игрок не скачает обновление
            mc.execute(() -> {
                if (!(mc.screen instanceof UpdateScreen)) {
                    mc.setScreen(new UpdateScreen());
                }
            });
        }
    }

    /** Запомнить, чем была запущена игра, чтобы после обновления перезапустить её автоматически. */
    private static void captureLaunch() {
        if (launchCaptured) {
            return;
        }
        launchCaptured = true;
        try {
            launchMain = System.getProperty("sun.java.command");
            launchCp = System.getProperty("java.class.path");
            javaHome = System.getProperty("java.home");
            launchDir = System.getProperty("user.dir");
            jvmArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();
            MinezoneAuth.LOGGER.info("Minezone: перезапуск после обновления: {} / {} / {}", javaHome, launchDir, launchMain);
        } catch (Exception e) {
            MinezoneAuth.LOGGER.error("Minezone: не удалось запомнить команду запуска", e);
        }
    }

    /** Начать скачивание всех недостающих файлов (по одному). */
    public static void requestAll() {
        if (downloading || needed.isEmpty()) {
            return;
        }
        downloading = true;
        batReady = false;
        requestIndex = 0;
        totalBytes = needed.stream().mapToLong(AuthPayloads.FileEntry::size).sum();
        downloadedBytes = 0;
        incoming.clear();
        PacketDistributor.sendToServer(new AuthPayloads.FileRequest(needed.get(0).name()));
    }


    public static void handleFileChunk(AuthPayloads.FileChunk chunk) {
        ByteArrayOutputStream buf = incoming.computeIfAbsent(chunk.name(), k -> new ByteArrayOutputStream());
        buf.write(chunk.data(), 0, chunk.data().length);
        downloadedBytes += chunk.data().length;
        if (chunk.index() != chunk.total() - 1) {
            return;
        }
        incoming.remove(chunk.name());
        byte[] all = buf.toByteArray();
        AuthPayloads.FileEntry entry = manifest.stream()
                .filter(e -> e.name().equals(chunk.name()))
                .findFirst()
                .orElse(null);
        boolean ok = entry != null && sha1Hex(all).equalsIgnoreCase(entry.sha1());
        if (ok) {
            saveDownloaded(chunk.name(), all);
        }
        requestIndex++;
        if (requestIndex < needed.size()) {
            PacketDistributor.sendToServer(new AuthPayloads.FileRequest(needed.get(requestIndex).name()));
        } else {
            downloading = false;
            if (ok) {
                writeBat();
                registerShutdownHook();
                batReady = true;
                restartTicks = 100; // ~5 секунд на прочтение сообщения, потом игра перезапустится сама
            }
        }
    }

    public static void handleFileDone(AuthPayloads.FileDone done) {
        if (!done.ok()) {
            downloading = false;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal("§c[Minezone] Ошибка загрузки файла "
                        + done.name() + ": " + done.message()), false);
            }
        }
    }

    private static void saveDownloaded(String name, byte[] data) {
        try {
            Path dir = FMLPaths.MODSDIR.get().resolve(".updates");
            Files.createDirectories(dir);
            Files.write(dir.resolve(name), data);
            MinezoneAuth.LOGGER.info("Minezone: файл {} сохранён в mods/.updates/", name);
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Minezone: не удалось сохранить {}", name, e);
        }
    }

    private static String sha1Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
        } catch (Exception e) {
            return "";
        }
    }

    /** Скрипт замены файлов после выхода из игры (только ASCII — для cmd). */
    private static void writeBat() {
        StringBuilder sb = new StringBuilder();
        sb.append("@echo off\r\n");
        sb.append("title Minezone mod updater\r\n");
        sb.append("chcp 65001 >nul\r\n");
        sb.append("timeout /t 3 /nobreak >nul\r\n");
        sb.append("cd /d \"%~dp0\"\r\n");
        sb.append("echo [Minezone] Applying client update...\r\n");
        for (AuthPayloads.FileEntry e : needed) {
            String n = e.name();
            sb.append("move /Y \"mods\\.updates\\").append(n).append("\" \"mods\\").append(n).append("\" >nul\r\n");
            sb.append("if errorlevel 1 goto fail\r\n");
            if (n.startsWith("minezoneauth-")) {
                sb.append("for %%f in (\"mods\\minezoneauth-*.jar\") do if /i not \"%%~nxf\"==\"")
                        .append(n).append("\" del \"%%f\"\r\n");
            }
        }
        // Возврат с Xaero на JourneyMap: удаляем jar'ы карт Xaero (клиентский переход).
        sb.append("del /q \"mods\\xaeroworldmap-*.jar\" 2>nul\r\n");
        sb.append("del /q \"mods\\xaerominimap-*.jar\" 2>nul\r\n");
        sb.append("del /q \"mods\\xaerolib-*.jar\" 2>nul\r\n");
        sb.append("rd /s /q \"mods\\.updates\" 2>nul\r\n");
        sb.append("echo [Minezone] Готово! Перезапуск игры...\r\n");
        sb.append("timeout /t 2 /nobreak >nul\r\n");
        if (launchMain != null && !launchMain.isEmpty() && !launchCp.isEmpty() && !javaHome.isEmpty()) {
            // Перезапуск отдельным скриптом: он повторяет команду запуска лаунчера
            // из ОРИГИНАЛЬНОЙ рабочей папки (Modrinth запускает игру из своей папки),
            // а ошибки пишет в minezone-relaunch.log — их будет видно, если что-то не так.
            StringBuilder rb = new StringBuilder();
            rb.append("@echo off\r\n");
            rb.append("chcp 65001 >nul\r\n");
            if (launchDir != null && !launchDir.isEmpty()) {
                rb.append("cd /d \"").append(esc(launchDir)).append("\"\r\n");
            }
            // Игра запускается в свёрнутом окне (java.exe, чтобы ошибки писались в лог),
            // а сам relaunch-скрипт сразу закрывается.
            rb.append("start \"Minezone\" /min cmd /c \"\\\"").append(esc(javaHome)).append("\\bin\\java.exe\\\"");
            for (String a : jvmArgs) {
                if (!a.isEmpty()) {
                    rb.append(" \\\"").append(esc(a)).append("\\\"");
                }
            }
            rb.append(" -cp \\\"").append(esc(launchCp)).append("\\\" ").append(esc(launchMain));
            rb.append(" >> \\\"%~dp0minezone-relaunch.log\\\" 2>&1\"\r\n");
            rb.append("exit\r\n");
            try {
                Files.writeString(FMLPaths.GAMEDIR.get().resolve("minezone-relaunch.bat"), rb.toString(), StandardCharsets.UTF_8);
                sb.append("start \"Minezone\" /min \"%~dp0minezone-relaunch.bat\"\r\n");
            } catch (IOException e) {
                MinezoneAuth.LOGGER.error("Minezone: не удалось записать relaunch-скрипт", e);
                sb.append("echo [Minezone] Не удалось перезапустить автоматически - открой лаунчер сам.\r\n");
                sb.append("pause\r\n");
            }
        } else {
            sb.append("echo [Minezone] Не удалось перезапустить автоматически - открой лаунчер сам.\r\n");
            sb.append("pause\r\n");
        }
        sb.append("exit\r\n");
        sb.append(":fail\r\n");
        sb.append("echo [Minezone] Update failed. Make sure the game is closed, then run this file again.\r\n");
        sb.append("pause\r\n");
        sb.append("exit\r\n");
        try {
            Files.writeString(FMLPaths.GAMEDIR.get().resolve("update-mods.bat"), sb.toString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Minezone: не удалось записать update-mods.bat", e);
        }
    }

    /** Экранирование спецсимволов для batch-файла. */
    private static String esc(String s) {
        return s.replace("^", "^^").replace("&", "^&").replace("|", "^|")
                .replace("<", "^<").replace(">", "^>").replace("%", "%%");
    }

    /** После выхода из игры автоматически запускаем скрипт замены. */
    private static void registerShutdownHook() {
        if (hookRegistered) {
            return;
        }
        hookRegistered = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                ProcessBuilder pb = new ProcessBuilder("cmd", "/c", "start", "", "/min", "update-mods.bat");
                pb.directory(FMLPaths.GAMEDIR.get().toFile());
                pb.start();
            } catch (Exception ignored) {
            }
        }, "MinezoneClientUpdater"));
    }
}
