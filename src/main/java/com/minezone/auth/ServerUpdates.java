package com.minezone.auth;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.minezone.auth.early.ServerManifest;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * АВТООБНОВЛЕНИЕ КЛИЕНТА — СЕРВЕРНАЯ ЧАСТЬ.
 * Сканирует config/minezoneauth/client-updates/ и раздаёт файлы игрокам
 * прямо через игровое соединение (манифест + чанки по 64 КБ).
 * Старые клиенты получают список после входа. Новые проверяют его на этапе Login.
 * Описания файлов (название мода и зачем он нужен) берутся из
 * config/minezoneauth/updates-info.json: { "file.jar": { "title": "...", "desc": "..." } }
 */
public final class ServerUpdates {
    private static final Path DIR = FMLPaths.CONFIGDIR.get().resolve("minezoneauth").resolve("client-updates");
    private static final int CHUNK = 64 * 1024;
    private static final long CACHE_LIMIT = 16L * 1024L * 1024L;

    private static final List<AuthPayloads.FileEntry> manifest = new ArrayList<>();
    private static List<AuthPayloads.FileEntry> legacyManifest = List.of();
    private static final Map<String, byte[]> cache = new HashMap<>();
    private static final Map<String, Info> infoMap = new HashMap<>();

    private record Info(String title, String desc) {
    }

    private ServerUpdates() {
    }

    /** Пересканировать папку с файлами (вызывается при старте сервера). */
    public static void reload() {
        manifest.clear();
        cache.clear();
        readInfo();
        List<Path> files = List.of();
        try {
            Files.createDirectories(DIR);
            try (var stream = Files.list(DIR)) {
                files = stream.toList();
            }
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("ServerUpdates: не удалось открыть {}", DIR, e);
        }
        for (Path p : ServerManifest.select(files, (file, reason) ->
                MinezoneAuth.LOGGER.warn("ServerUpdates: пропущен {} ({})", file.getFileName(), reason))) {
            String name = p.getFileName().toString();
            try {
                byte[] data = Files.readAllBytes(p);
                String sha1 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(data));
                manifest.add(new AuthPayloads.FileEntry(name, data.length, sha1));
                if (data.length <= CACHE_LIMIT) {
                    cache.put(name, data);
                }
                MinezoneAuth.LOGGER.info("ServerUpdates: файл {} ({} байт)", name, data.length);
            } catch (Exception e) {
                MinezoneAuth.LOGGER.error("ServerUpdates: не удалось прочитать {}", name, e);
            }
        }
        try {
            if (net.neoforged.fml.loading.FMLEnvironment.dist.isDedicatedServer())
                com.minezone.auth.early.Setup.initialize(DIR.getParent());
            com.minezone.auth.early.UpdateHost.reload(DIR.getParent(),
                manifest.stream().map(AuthPayloads.FileEntry::name).toList());
            MinezoneAuth.LOGGER.info("MineZone update certificate SHA-256: {}",com.minezone.auth.early.UpdateHost.fingerprint());
            MinezoneAuth.LOGGER.info("MineZone UpdateModpackPort={} (0 = game port)",com.minezone.auth.early.UpdateHost.port());
        } catch (Exception ex) {
            com.minezone.auth.early.UpdateHost.stop();
            MinezoneAuth.LOGGER.error("Early update service disabled", ex);
        }
        var bootstrap = ServerManifest.legacyBootstrap(DIR,
                manifest.stream().map(AuthPayloads.FileEntry::name).toList(),
                com.minezone.auth.early.UpdateHost.fingerprint() != null);
        legacyManifest = bootstrap == null ? List.copyOf(manifest)
                : manifest.stream().filter(entry -> entry.name().equals(bootstrap)).toList();
    }

    /** Отправить описания файлов (только в ответ на InfoRequest — старые клиенты их не просят). */
    public static void sendInfo(ServerPlayer p) {
        List<AuthPayloads.InfoEntry> entries = new ArrayList<>();
        for (AuthPayloads.FileEntry e : legacyManifest) {
            Info info = infoMap.getOrDefault(e.name(), new Info(e.name(), "Новый файл сборки сервера"));
            entries.add(new AuthPayloads.InfoEntry(e.name(), info.title(), info.desc()));
        }
        PacketDistributor.sendToPlayer(p, new AuthPayloads.InfoList(entries));
    }

    /** Читаем описания модов: config/minezoneauth/updates-info.json. */
    private static void readInfo() {
        infoMap.clear();
        Path f = FMLPaths.CONFIGDIR.get().resolve("minezoneauth").resolve("updates-info.json");
        try {
            if (!Files.exists(f)) {
                return;
            }
            JsonObject root = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> e : root.entrySet()) {
                JsonObject o = e.getValue().getAsJsonObject();
                String title = o.has("title") ? o.get("title").getAsString() : e.getKey();
                String desc = o.has("desc") ? o.get("desc").getAsString() : "";
                infoMap.put(e.getKey(), new Info(title, desc));
            }
        } catch (Exception ex) {
            MinezoneAuth.LOGGER.error("ServerUpdates: ошибка чтения updates-info.json", ex);
        }
    }

    public static String serverVersion() {
        return ModList.get().getModContainerById(MinezoneAuth.MODID)
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse("?");
    }

    static boolean hasUpdates() { return !manifest.isEmpty(); }

    /** Отправить манифест игроку (при входе). */
    public static void sendManifest(ServerPlayer p) {
        PacketDistributor.sendToPlayer(p, new AuthPayloads.FileList(serverVersion(), legacyManifest));
    }

    /** Обработать запрос файла от клиента: стримим чанками + финальный ack. */
    public static void handleRequest(ServerPlayer p, String name) {
        AuthPayloads.FileEntry entry = legacyManifest.stream()
                .filter(e -> e.name().equals(name))
                .findFirst()
                .orElse(null);
        if (entry == null) {
            PacketDistributor.sendToPlayer(p, new AuthPayloads.FileDone(name, false, "Файл не найден на сервере"));
            return;
        }
        UpdateWarnings.stop(p);
        com.minezone.auth.early.SyncTracker.requested(p.getUUID(),entry.name(),System.currentTimeMillis());
        byte[] data = cache.get(name);
        if (data == null) {
            try {
                data = Files.readAllBytes(DIR.resolve(name));
            } catch (IOException e) {
                MinezoneAuth.LOGGER.error("ServerUpdates: ошибка чтения {}", name, e);
                PacketDistributor.sendToPlayer(p, new AuthPayloads.FileDone(name, false, "Ошибка чтения файла на сервере"));
                return;
            }
        }
        int total = (data.length + CHUNK - 1) / CHUNK;
        for (int i = 0; i < total; i++) {
            int from = i * CHUNK;
            int to = Math.min(data.length, from + CHUNK);
            byte[] slice = new byte[to - from];
            System.arraycopy(data, from, slice, 0, slice.length);
            PacketDistributor.sendToPlayer(p, new AuthPayloads.FileChunk(name, i, total, slice));
        }
        PacketDistributor.sendToPlayer(p, new AuthPayloads.FileDone(name, true, ""));
    }
}
