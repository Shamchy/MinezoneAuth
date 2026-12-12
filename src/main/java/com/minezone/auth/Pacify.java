package com.minezone.auth;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingChangeTargetEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * «Мирный режим» мобов для владельца: по клавише (пакет PacifyToggle) или команде
 * /mzauth pacify. Пока режим включён, злобные мобы не могут выбрать владельца
 * целью (LivingChangeTargetEvent) и их цели периодически снимаются (подстраховка).
 */
@EventBusSubscriber(modid = MinezoneAuth.MODID, bus = EventBusSubscriber.Bus.GAME)
public final class Pacify {
    private static int sweepCounter = 0;

    private Pacify() {
    }

    /** Переключить режим. Работает только для владельца из owner.txt. */
    public static void toggle(ServerPlayer sp) {
        if (!AuthManager.get().isOwner(sp.getGameProfile().getName())) {
            sp.sendSystemMessage(Component.literal("§cНедостаточно прав."));
            return;
        }
        boolean now = !AuthManager.get().isPacifyOn();
        AuthManager.get().setPacifyOn(now);
        sp.sendSystemMessage(Component.literal(now
                ? "§aМирный режим мобов включён — мобы вас игнорируют."
                : "§eМирный режим мобов выключен — мобы снова агрессивны."));
        PacketDistributor.sendToPlayer(sp, new AuthPayloads.PacifyState(now));
    }

    @SubscribeEvent
    public static void onTargetChange(LivingChangeTargetEvent e) {
        if (!AuthManager.get().isPacifyOn()) {
            return;
        }
        if (e.getNewAboutToBeSetTarget() instanceof ServerPlayer sp
                && AuthManager.get().isOwner(sp.getGameProfile().getName())) {
            e.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onTick(ServerTickEvent.Post e) {
        if (!AuthManager.get().isPacifyOn()) {
            return;
        }
        MinecraftServer server = e.getServer();
        String owner = AuthManager.get().owner();
        if (owner.isEmpty()) {
            return;
        }
        ServerPlayer sp = server.getPlayerList().getPlayerByName(owner);
        if (sp == null) {
            return;
        }
        if (++sweepCounter < 5) {
            return;
        }
        sweepCounter = 0;
        AABB box = new AABB(sp.blockPosition()).inflate(64.0);
        for (Mob mob : sp.serverLevel().getEntitiesOfClass(Mob.class, box)) {
            if (mob.getTarget() == sp) {
                mob.setTarget(null);
            }
        }
    }
}
