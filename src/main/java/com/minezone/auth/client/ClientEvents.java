package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.client.settings.KeyModifier;

@EventBusSubscriber(modid = MinezoneAuth.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class ClientEvents {
    private ClientEvents() {
    }

    // Xaero also binds its waypoint list to U. Leave Shift+U and remapped keys to Xaero.
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMapKey(ClientTickEvent.Pre event) {
        while (ClientKeys.UPDATE.consumeClick()) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.screen != null) continue;
            net.minecraft.client.KeyMapping waypoints = null;
            for (var key : mc.options.keyMappings) {
                if ("gui.xaero_waypoints_key".equals(key.getName()) && key.getKey().equals(ClientKeys.UPDATE.getKey())) {
                    waypoints = key;
                    break;
                }
            }
            if (waypoints != null && MapPresentation.current() != MapPresentation.JOURNEY
                    && ClientKeys.UPDATE.getKeyModifier() == KeyModifier.NONE) {
                var modifier = waypoints.getKeyModifier();
                if (modifier == KeyModifier.NONE ? net.minecraft.client.gui.screens.Screen.hasShiftDown()
                        : modifier.isActive(waypoints.getKeyConflictContext())) continue;
            }
            if (ChoiceMenu.openInGame(mc)) {
                if (waypoints != null) while (waypoints.consumeClick()) { /* same physical press */ }
            } else if (waypoints == null) {
                mc.player.displayClientMessage(
                        net.minecraft.network.chat.Component.literal("§7[Minezone] Проверка обновлений выполняется при подключении."), true);
            }
        }
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post e) {
        while (ClientKeys.PACIFY.consumeClick()) {
            PacketDistributor.sendToServer(new AuthPayloads.PacifyToggle(true));
        }
        while (ClientKeys.REGIONS.consumeClick()) {
            ClientRegions.visible = !ClientRegions.visible;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(
                        net.minecraft.network.chat.Component.literal("§7[Minezone] Границы государств: "
                                + (ClientRegions.visible ? "§aпоказаны" : "§cскрыты")), true);
            }
        }
    }
}
