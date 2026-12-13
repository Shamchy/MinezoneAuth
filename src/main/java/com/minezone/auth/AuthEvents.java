package com.minezone.auth;

import net.minecraft.network.chat.Component;
import com.minezone.auth.early.SyncTracker;
import com.minezone.auth.early.SyncReport;
import net.minecraft.network.Connection;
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

    public static void markClean(Connection connection) {
        clean.add(connection);
    }

    @SubscribeEvent
    public static void onStop(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        com.minezone.auth.early.UpdateHost.stop();
        clean.clear();
        UpdateWarnings.clear();
        SyncTracker.clear();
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
                UpdateWarnings.watch(sp, Regions.clientHas(sp, AuthPayloads.InfoRequest.TYPE));
            }
        }
        ServerUpdates.sendManifest(sp);
        Regions.get().onLogin(sp);
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        UpdateWarnings.stop((ServerPlayer) e.getEntity());
        AuthManager.get().onLogout((ServerPlayer) e.getEntity());
        Regions.get().onLogout((ServerPlayer) e.getEntity());
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        AuthManager.get().tickAll(e.getServer());
        Regions.get().tick(e.getServer());
        MigrationGate.tick(e.getServer());
        var server = e.getServer();
        if (server.getTickCount() % 20 != 0) return;
        for (var player : server.getPlayerList().getPlayers()) {
            boolean authorized = !AuthManager.get().isPending(player.getUUID()) && !MigrationGate.isLimbo(player.getUUID());
            UpdateWarnings.tick(player, authorized);
            if (authorized && clean.remove(player.connection.getConnection()))
                SyncTracker.begin(player.getUUID(),player.getGameProfile().getName(),SyncReport.CLEAN,System.currentTimeMillis());
        }
        if (server.getTickCount() % 100 != 0) return;
        for (var alert : SyncTracker.alerts(System.currentTimeMillis())) {
            MinezoneAuth.LOGGER.warn("MineZone mods: {}", alert);
            for (var player : server.getPlayerList().getPlayers()) {
                if (player.hasPermissions(2) && !AuthManager.get().isPending(player.getUUID())
                        && !MigrationGate.isLimbo(player.getUUID())) {
                    player.sendSystemMessage(Component.literal("§6[Моды] §r"+alert+" §7• /mzauth mods <ник>"));
                }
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
                && (AuthManager.get().isPending(sp.getUUID()) || MigrationGate.isLimbo(sp.getUUID()))) {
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
