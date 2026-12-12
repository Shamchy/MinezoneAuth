package com.minezone.auth;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Ворота «сервер переехал»: если на сервере лежит config/minezoneauth/migration.json
 * с enabled=true, то заходить могут только игроки из списка allowed.
 * Остальным клиент показывает ЭКРАН ПЕРЕЕЗДА (с кнопкой «Скопировать адрес»),
 * а через минуту сервер сам выкидывает их с текстовым сообщением
 * (фоллбэк для старых клиентов, у которых нет такого экрана).
 */
public final class MigrationGate {
    private static boolean enabled = false;
    private static String message = "";
    private static String address = "";
    private static final Set<String> allowed = new HashSet<>();
    private static final Map<UUID, Integer> limbo = new HashMap<>(); // uuid -> оставшиеся тики
    private static final int KICK_AFTER_TICKS = 20 * 60; // 60 секунд на прочтение экрана

    private MigrationGate() {
    }

    public static void load() {
        enabled = false;
        message = "";
        address = "";
        allowed.clear();
        Path f = FMLPaths.CONFIGDIR.get().resolve("minezoneauth").resolve("migration.json");
        try {
            if (!Files.exists(f)) {
                return;
            }
            JsonObject root = JsonParser.parseString(Files.readString(f)).getAsJsonObject();
            enabled = root.has("enabled") && root.get("enabled").getAsBoolean();
            message = root.has("message") ? root.get("message").getAsString() : "";
            address = root.has("address") ? root.get("address").getAsString() : "";
            if (root.has("allowed")) {
                for (JsonElement e : root.getAsJsonArray("allowed")) {
                    allowed.add(e.getAsString().toLowerCase(Locale.ROOT));
                }
            }
            MinezoneAuth.LOGGER.info("MigrationGate: enabled={}, allowed={}, address={}", enabled, allowed, address);
        } catch (Exception ex) {
            MinezoneAuth.LOGGER.error("MigrationGate: ошибка чтения migration.json", ex);
        }
    }

    /** Проверить игрока при входе. true — игрок не допущен (показан экран переезда/лимбо). */
    public static boolean check(ServerPlayer p) {
        if (!enabled) {
            return false;
        }
        String name = p.getGameProfile().getName().toLowerCase(Locale.ROOT);
        if (allowed.contains(name)) {
            return false;
        }
        limbo.put(p.getUUID(), KICK_AFTER_TICKS);
        try {
            PacketDistributor.sendToPlayer(p, new AuthPayloads.MigrationNotice(
                    address,
                    (message == null || message.isEmpty()) ? "Сервер переехал на новый адрес!" : message));
        } catch (Exception ex) {
            // Старый клиент без пакета migration_notice: NeoForge не даст отправить.
            // Игрок останется в лимбо и будет выкинут таймером с текстовым сообщением.
            MinezoneAuth.LOGGER.warn("MigrationGate: клиент не знает пакет migration_notice, игрок {} будет выкинут таймером", name);
        }
        return true;
    }

    /** Игрок в лимбо (ждёт выкидывания) — блокируем ему чат и команды. */
    public static boolean isLimbo(UUID uuid) {
        return limbo.containsKey(uuid);
    }

    /** Тик: выкидываем лимбо-игроков по таймеру (страховка для старых клиентов). */
    public static void tick(MinecraftServer server) {
        if (limbo.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, Integer>> it = limbo.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Integer> e = it.next();
            int left = e.getValue() - 1;
            if (left <= 0) {
                it.remove();
                ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
                if (p != null) {
                    p.connection.disconnect(Component.literal(
                            (message == null || message.isEmpty()) ? "Сервер переехал на новый адрес!" : message));
                }
            } else {
                e.setValue(left);
            }
        }
    }
}
