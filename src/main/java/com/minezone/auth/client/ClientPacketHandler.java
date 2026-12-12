package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public final class ClientPacketHandler {
    private ClientPacketHandler() {
    }

    public static void handleState(AuthPayloads.State state, IPayloadContext context) {
        context.enqueueWork(() -> {
            Minecraft mc = Minecraft.getInstance();
            if (state.mode().equals("OK")) {
                if (mc.screen instanceof AuthScreen) {
                    mc.setScreen(null);
                }
                return;
            }
            mc.setScreen(new AuthScreen(state));
        });
    }

    public static void handlePacifyState(AuthPayloads.PacifyState state, IPayloadContext context) {
        context.enqueueWork(() -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal(state.on()
                        ? "§aМирный режим мобов включён — мобы вас игнорируют"
                        : "§eМирный режим мобов выключен"), true);
            }
        });
    }

    public static void handleFileList(AuthPayloads.FileList list, IPayloadContext context) {
        context.enqueueWork(() -> ClientUpdates.handleFileList(list));
    }

    public static void handleFileChunk(AuthPayloads.FileChunk chunk, IPayloadContext context) {
        context.enqueueWork(() -> ClientUpdates.handleFileChunk(chunk));
    }

    public static void handleFileDone(AuthPayloads.FileDone done, IPayloadContext context) {
        context.enqueueWork(() -> ClientUpdates.handleFileDone(done));
    }

    public static void handleInfoList(AuthPayloads.InfoList list, IPayloadContext context) {
        context.enqueueWork(() -> ClientUpdates.handleInfoList(list));
    }

    public static void handleMigrationNotice(AuthPayloads.MigrationNotice notice, IPayloadContext context) {
        context.enqueueWork(() -> {
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
                if (!(mc.screen instanceof MigrationScreen)) {
                    mc.setScreen(new MigrationScreen(notice.address(), notice.message()));
                }
            });
        });
    }

    public static void handleRegionList(AuthPayloads.RegionList list, IPayloadContext context) {
        context.enqueueWork(() -> ClientRegions.handleRegionList(list));
    }

    public static void handleRegionEnter(AuthPayloads.RegionEnter enter, IPayloadContext context) {
        context.enqueueWork(() -> ClientRegions.handleRegionEnter(enter));
    }

    public static void handleRegionDraft(AuthPayloads.RegionDraft draft, IPayloadContext context) {
        context.enqueueWork(() -> ClientRegions.handleRegionDraft(draft));
    }

    public static void handleRegionBorders(AuthPayloads.RegionBorders borders, IPayloadContext context) {
        context.enqueueWork(() -> ClientRegions.setBorders(borders.on()));
    }
}
