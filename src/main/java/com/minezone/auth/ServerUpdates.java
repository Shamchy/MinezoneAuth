package com.minezone.auth;

import com.minezone.auth.early.ServerManifest;
import com.minezone.auth.early.Setup;
import com.minezone.auth.early.UpdateHost;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/** Раздача JAR через TLS на этапе Login. Старые игровые каналы остаются для совместимости. */
public final class ServerUpdates {
    private static boolean hasUpdates;
    private static Upgrade upgrade;

    private ServerUpdates() {}

    public static void reload() {
        hasUpdates = false;
        upgrade = null;
        var config = FMLPaths.CONFIGDIR.get().resolve("minezoneauth");
        var dir = config.resolve("client-updates");
        try {
            Files.createDirectories(dir);
            List<String> names;
            try (var stream = Files.list(dir)) {
                names = ServerManifest.select(stream.toList(), (file, reason) ->
                        MinezoneAuth.LOGGER.warn("ServerUpdates: пропущен {} ({})", file.getFileName(), reason))
                        .stream().map(path -> path.getFileName().toString()).toList();
            }
            hasUpdates = !names.isEmpty();
            if (FMLEnvironment.dist.isDedicatedServer()) Setup.initialize(config);
            UpdateHost.reload(config, names);
            if (UpdateHost.fingerprint() != null) {
                try {
                    upgrade = upgrade(dir, names, serverVersion());
                } catch (Exception ex) {
                    MinezoneAuth.LOGGER.error("Legacy Auth upgrade unavailable", ex);
                }
                names.forEach(name -> MinezoneAuth.LOGGER.info("ServerUpdates: файл {}", name));
            }
            MinezoneAuth.LOGGER.info("MineZone update certificate SHA-256: {}", UpdateHost.fingerprint());
            MinezoneAuth.LOGGER.info("MineZone UpdateModpackPort={} (0 = game port)", UpdateHost.port());
        } catch (Exception ex) {
            UpdateHost.stop();
            MinezoneAuth.LOGGER.error("Early update service disabled", ex);
        }
    }

    public static String serverVersion() {
        return ModList.get().getModContainerById(MinezoneAuth.MODID)
                .map(c -> c.getModInfo().getVersion().toString())
                .orElse("?");
    }

    static boolean hasUpdates() { return hasUpdates; }

    static boolean offersCurrentAuth() { return upgrade != null; }

    record Upgrade(AuthPayloads.FileEntry entry, byte[] bytes) {
        void chunks(java.util.function.Consumer<AuthPayloads.FileChunk> send) {
            int size = 64 * 1024;
            int total = (bytes.length + size - 1) / size;
            for (int i = 0; i < total; i++) {
                send.accept(new AuthPayloads.FileChunk(entry.name(), i, total,
                        Arrays.copyOfRange(bytes, i * size, Math.min(bytes.length, (i + 1) * size))));
            }
        }
    }

    static Upgrade upgrade(Path dir, List<String> names, String version) throws Exception {
        for (String name : names) {
            var path = dir.resolve(name);
            if (!ServerManifest.isCurrentAuth(path, version)) continue;
            try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                int limit = 16 * 1024 * 1024;
                byte[] bytes = in.readNBytes(limit + 1);
                if (bytes.length == 0 || bytes.length > limit) return null;
                // SHA-1 is required by the 1.3.x wire format. Login TLS uses SHA-256.
                var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
                return new Upgrade(new AuthPayloads.FileEntry(name, bytes.length, digest), bytes);
            }
        }
        return null;
    }

    static AuthPayloads.FileList legacyManifest(String version, Upgrade offer, boolean offered) {
        return new AuthPayloads.FileList(version,
                offered && offer != null ? List.of(offer.entry()) : List.of());
    }

    public static void sendManifest(ServerPlayer player) {
        // Clear pending downloads on login. Never open the updater over the login screen.
        PacketDistributor.sendToPlayer(player, legacyManifest(serverVersion(), upgrade, false));
    }

    static AuthPayloads.InfoList upgradeWarning(Upgrade offer) {
        return new AuthPayloads.InfoList(List.of(new AuthPayloads.InfoEntry(offer.entry().name(),
                "Только Windows • Моды Xaero удалятся без копии",
                "Также удалятся старые minezoneauth-*.jar и mods/.updates.")));
    }

    static List<CustomPacketPayload> upgradeOffer(String version, Upgrade offer, boolean inline) {
        if (offer == null) return List.of();
        var manifest = legacyManifest(version, offer, true);
        // 1.3.5/6 enable Download immediately when the manifest arrives. Seed the
        // description cache first, before the client can open its blocking screen.
        return inline ? List.of(upgradeWarning(offer), manifest) : List.of(manifest);
    }

    static void offerUpgrade(ServerPlayer player, boolean inline) {
        for (var packet : upgradeOffer(serverVersion(), upgrade, inline))
            PacketDistributor.sendToPlayer(player, packet);
    }

    public static void sendInfo(ServerPlayer player) {
        if (upgrade != null && UpdateWarnings.acknowledgeInfoRequest(player))
            PacketDistributor.sendToPlayer(player, upgradeWarning(upgrade));
    }

    public static void handleRequest(ServerPlayer player, String name) {
        if (upgrade == null || !upgrade.entry().name().equals(name) || !UpdateWarnings.canRequestFile(player)) {
            PacketDistributor.sendToPlayer(player, new AuthPayloads.FileDone(name, false,
                    "Обновление недоступно. Проверь личное сообщение MineZone в чате."));
            return;
        }
        UpdateWarnings.stop(player);
        com.minezone.auth.early.SyncTracker.requested(player.getUUID(), name, System.currentTimeMillis());
        upgrade.chunks(chunk -> PacketDistributor.sendToPlayer(player, chunk));
        PacketDistributor.sendToPlayer(player, new AuthPayloads.FileDone(name, true, ""));
    }
}
