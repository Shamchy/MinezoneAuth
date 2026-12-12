package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

@EventBusSubscriber(modid = MinezoneAuth.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class ClientEvents {
    private ClientEvents() {
    }

    @SubscribeEvent
    public static void onClientTick(ClientTickEvent.Post e) {
        while (ClientKeys.PACIFY.consumeClick()) {
            PacketDistributor.sendToServer(new AuthPayloads.PacifyToggle(true));
        }
        while (ClientKeys.UPDATE.consumeClick()) {
            Minecraft mc = Minecraft.getInstance();
            if (!ClientUpdates.needed().isEmpty()) {
                mc.setScreen(new UpdateScreen());
            } else if (mc.player != null) {
                mc.player.displayClientMessage(
                        net.minecraft.network.chat.Component.literal("§7[Minezone] Нет доступных обновлений."), true);
            }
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
