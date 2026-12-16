package com.minezone.auth;

import net.minecraft.network.chat.Component;
import com.minezone.auth.api.MineZoneAccess;
import com.minezone.auth.storage.DatabaseBackups;
import com.minezone.auth.storage.StorageGuard;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import com.minezone.auth.early.SyncTracker;
import com.minezone.auth.early.SyncReport;
import net.minecraft.network.Connection;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameRules;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

@EventBusSubscriber(modid = MinezoneAuth.MODID, bus = EventBusSubscriber.Bus.GAME)
public final class AuthEvents {
    // A login reply is not proof of account ownership. Clear alerts only after authorization.
    private static final Set<Connection> clean = Collections.synchronizedSet(
            Collections.newSetFromMap(new WeakHashMap<>()));
    private static final Set<Connection> backupNotified = Collections.newSetFromMap(new WeakHashMap<>());

    public static void markClean(Connection connection) {
        clean.add(connection);
    }

    @SubscribeEvent
    public static void onStop(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        com.minezone.auth.early.UpdateHost.stop();
        clean.clear();
        backupNotified.clear();
        UpdateWarnings.clear();
        DatabaseBackups.stop();
        SyncTracker.stop();
        SyncTracker.clear();
    }

    @SubscribeEvent
    public static void onStopped(ServerStoppedEvent event) {
        DatabaseBackups.stop();
        SyncTracker.stop();
        SyncTracker.clear();
        AuthManager.shutdown();
        Regions.shutdown();
    }

    @SubscribeEvent
    public static void loadStorage(ServerStartingEvent event) {
        var dir = FMLPaths.CONFIGDIR.get().resolve("minezoneauth");
        try {
            StorageGuard.verifyBeforeOpen(dir);
            boolean importingAccounts = importing(dir, "accounts");
            boolean importingRegions = importing(dir, "regions");
            var auth = AuthManager.get();
            var regions = Regions.get();
            SyncTracker.start(dir.resolve("updates.db"));
            StorageGuard.markReady(dir);
            DatabaseBackups.start(dir);
            if (importingAccounts)
                MinezoneAuth.LOGGER.info("MinezoneAuth SQLite migration verified for accounts.json");
            if (importingRegions)
                MinezoneAuth.LOGGER.info("MinezoneAuth SQLite migration verified for regions.json");
            MinezoneAuth.LOGGER.info("MinezoneAuth storage verified: {}", auth.storageStatus().getFirst());
        } catch (Exception | LinkageError error) {
            DatabaseBackups.stop();
            SyncTracker.stop();
            AuthManager.shutdown();
            Regions.shutdown();
            throw new IllegalStateException("MineZone storage unavailable. Check config/minezoneauth and backups before allowing logins.", error);
        }
    }

    private static boolean importing(Path directory, String name) {
        return Files.isRegularFile(directory.resolve(name + ".json"), LinkOption.NOFOLLOW_LINKS)
                && Files.notExists(directory.resolve(name + ".db"), LinkOption.NOFOLLOW_LINKS);
    }

    private AuthEvents() {
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        ServerPlayer sp = (ServerPlayer) e.getEntity();
        // Ворота «сервер переехал»: посторонним — экран переезда, дальше ничего не шлём
        if (MigrationGate.check(sp)) {
            return;
        }
        AuthManager.get().onJoin(sp);
        if (!sp.connection.getConnection().isMemoryConnection() && !clean.contains(sp.connection.getConnection())) {
            SyncTracker.withoutReport(sp.getUUID(),sp.getGameProfile().getName(),System.currentTimeMillis());
            if (ServerUpdates.hasUpdates()) {
                UpdateWarnings.watch(sp, ServerUpdates.offersCurrentAuth());
            }
        }
        ServerUpdates.sendManifest(sp);
        Regions.get().onLogin(sp);
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        var player = (ServerPlayer) e.getEntity();
        backupNotified.remove(player.connection.getConnection());
        UpdateWarnings.stop(player);
        AuthManager.get().onLogout(player);
        Regions.get().onLogout(player);
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        AuthManager.get().tickAll(e.getServer());
        Regions.get().tick(e.getServer());
        MigrationGate.tick(e.getServer());
        var server = e.getServer();
        if (server.getTickCount() % 20 != 0) return;
        for (var player : server.getPlayerList().getPlayers()) {
            boolean authorized = MineZoneAccess.allowed(player, MineZoneAccess.SESSION_READY);
            UpdateWarnings.tick(player, authorized);
            if (authorized && clean.remove(player.connection.getConnection()))
                SyncTracker.begin(player.getUUID(),player.getGameProfile().getName(),SyncReport.CLEAN,System.currentTimeMillis());
        }
        if (server.getTickCount() % 100 != 0) return;
        notifyBackupFailures(server);
        for (var alert : SyncTracker.alerts(System.currentTimeMillis())) {
            MinezoneAuth.LOGGER.warn("MineZone mods: {}", alert);
            for (var player : server.getPlayerList().getPlayers()) {
                if (MineZoneAccess.allowed(player, MineZoneAccess.UPDATES_VIEW)) {
                    player.sendSystemMessage(Component.literal("§6[Моды] §r"+alert+" §7• /mzauth mods <ник>"));
                }
            }
        }
    }

    private static void notifyBackupFailures(MinecraftServer server) {
        if (DatabaseBackups.status().stream().noneMatch(DatabaseBackups.Status::failed)) {
            backupNotified.clear();
            return;
        }
        var auth = AuthManager.get();
        for (var player : server.getPlayerList().getPlayers()) {
            String name = player.getGameProfile().getName();
            if (MineZoneAccess.allowed(player, MineZoneAccess.SESSION_READY)
                    && (player.hasPermissions(2) || auth.isAdmin(name) || auth.isOwner(name))
                    && backupNotified.add(player.connection.getConnection())) {
                player.sendSystemMessage(Component.literal("§c[MineZone] Не удалось создать резервную копию SQLite. "
                        + "Проверьте журнал сервера."));
            }
        }
    }

    @SubscribeEvent
    public static void onChat(ServerChatEvent e) {
        if (AuthManager.get().isPending(e.getPlayer().getUUID())) {
            e.setCanceled(true);
            e.getPlayer().sendSystemMessage(Component.literal("§cСначала войдите в аккаунт!"));
            return;
        }
        if (MigrationGate.isLimbo(e.getPlayer().getUUID())) {
            e.setCanceled(true);
            return;
        }
        Component tag = Regions.get().chatTag(e.getPlayer());
        if (tag != null) {
            e.setMessage(tag.copy().append(e.getMessage()));
        }
    }

    @SubscribeEvent
    public static void onCommand(CommandEvent e) {
        if (e.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer sp
                && !MineZoneAccess.allowed(sp, MineZoneAccess.SESSION_READY)) {
            e.setCanceled(true);
            sp.sendSystemMessage(Component.literal("§cСначала войдите в аккаунт!"));
        }
    }

    /**
     * Отключаем ванильную запись команд игроков в консоль (logAdminCommands).
     * Вместо неё OwnerPrivacy пишет в лог команды остальных админов —
     * команды владельца в консоль не попадают вообще.
     */
    @SubscribeEvent
    public static void onServerStarted(ServerStartedEvent e) {
        MinecraftServer server = e.getServer();
        server.getGameRules().getRule(GameRules.RULE_LOGADMINCOMMANDS).set(false, server);
        ServerUpdates.reload();
        MigrationGate.load();
        Regions.get();
        BlueMapRegions.init();
        JourneyMapRegions.pushAll();
    }
}
