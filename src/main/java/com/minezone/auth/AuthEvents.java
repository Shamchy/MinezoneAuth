package com.minezone.auth;

import net.minecraft.network.chat.Component;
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
    @SubscribeEvent
    public static void onStop(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        com.minezone.auth.early.UpdateHost.stop();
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
        ServerUpdates.sendManifest(sp);
        Regions.get().onLogin(sp);
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        AuthManager.get().onLogout((ServerPlayer) e.getEntity());
        Regions.get().onLogout((ServerPlayer) e.getEntity());
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        AuthManager.get().tickAll(e.getServer());
        Regions.get().tick(e.getServer());
        MigrationGate.tick(e.getServer());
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
