package com.minezone.auth;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final Pattern VERSIONED = Pattern.compile("(.*)-\\d+[^/\\\\-]*\\.jar$");

    private static final List<AuthPayloads.FileEntry> manifest = new ArrayList<>();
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
        List<Path> files = new ArrayList<>();
        try {
            Files.createDirectories(DIR);
            try (var stream = Files.list(DIR)) {
                files = stream.filter(Files::isRegularFile).toList();
            }
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("ServerUpdates: не удалось открыть {}", DIR, e);
        }
        // Оставляем только самую свежую версию одинаковых модов: старые jar'ы у игроков
        // удаляются скриптом, и если бы мы раздавали и старую версию — клиент качал бы её вечно.
        Map<String, Path> best = new HashMap<>();
        for (Path p : files) {
            String name = p.getFileName().toString();
            String key = baseName(name);
            Path old = best.get(key);
            if (old == null || cmpVer(versionOf(name), versionOf(old.getFileName().toString())) > 0) {
                best.put(key, p);
            }
        }
        for (Path p : best.values()) {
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
    }

    /** Отправить описания файлов (только в ответ на InfoRequest — старые клиенты их не просят). */
    public static void sendInfo(ServerPlayer p) {
        List<AuthPayloads.InfoEntry> entries = new ArrayList<>();
        for (AuthPayloads.FileEntry e : manifest) {
            Info info = infoMap.getOrDefault(e.name(), new Info(e.name(), "Новый файл сборки сервера"));
            entries.add(new AuthPayloads.InfoEntry(e.name(), info.title(), info.desc()));
        }
        PacketDistributor.sendToPlayer(p, new AuthPayloads.InfoList(entries));
    }

    /** Имя файла без версии: "minezoneauth-1.3.5.jar" -> "minezoneauth.jar"; без версии — как есть. */
    private static String baseName(String name) {
        Matcher m = VERSIONED.matcher(name);
        return m.matches() ? m.group(1) + ".jar" : name;
    }

    /** Версия из имени файла: "minezoneauth-1.3.5.jar" -> "1.3.5"; нет — "". */
    private static String versionOf(String name) {
        Matcher m = VERSIONED.matcher(name);
        if (!m.matches()) {
            return "";
        }
        return name.substring(m.group(1).length() + 1, name.length() - 4);
    }

    /** Числовое сравнение версий ("1.3.10" > "1.3.9"). */
    private static int cmpVer(String a, String b) {
        Matcher ma = Pattern.compile("\\d+|\\D+").matcher(a);
        Matcher mb = Pattern.compile("\\d+|\\D+").matcher(b);
        while (ma.find() && mb.find()) {
            String sa = ma.group();
            String sb = mb.group();
            if (Character.isDigit(sa.charAt(0)) && Character.isDigit(sb.charAt(0))) {
                int c = Long.compare(Long.parseLong(sa), Long.parseLong(sb));
                if (c != 0) {
                    return c;
                }
            } else {
                int c = sa.compareTo(sb);
                if (c != 0) {
                    return c;
                }
            }
        }
        return 0;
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

    /** Отправить манифест игроку (при входе). */
    public static void sendManifest(ServerPlayer p) {
        PacketDistributor.sendToPlayer(p, new AuthPayloads.FileList(serverVersion(), List.copyOf(manifest)));
    }

    /** Обработать запрос файла от клиента: стримим чанками + финальный ack. */
    public static void handleRequest(ServerPlayer p, String name) {
        AuthPayloads.FileEntry entry = manifest.stream()
                .filter(e -> e.name().equals(name))
                .findFirst()
                .orElse(null);
        if (entry == null) {
            PacketDistributor.sendToPlayer(p, new AuthPayloads.FileDone(name, false, "Файл не найден на сервере"));
            return;
        }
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
