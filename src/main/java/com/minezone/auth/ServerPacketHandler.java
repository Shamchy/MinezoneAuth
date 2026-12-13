package com.minezone.auth;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public final class ServerPacketHandler {
    private ServerPacketHandler() {
    }

    public static void handleSubmit(AuthPayloads.Submit payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sp) {
                AuthManager.get().handleSubmit(sp, payload);
            }
        });
    }

    public static void handlePacifyToggle(AuthPayloads.PacifyToggle payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sp) {
                Pacify.toggle(sp);
            }
        });
    }

    public static void handleFileRequest(AuthPayloads.FileRequest payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sp) {
                ServerUpdates.handleRequest(sp, payload.name());
            }
        });
    }

    public static void handleInfoRequest(AuthPayloads.InfoRequest payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sp) {
                UpdateWarnings.onInfoRequest(sp);
                ServerUpdates.sendInfo(sp);
            }
        });
    }

    public static void handleRegionPoint(AuthPayloads.RegionPoint payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sp) {
                Regions.get().pointByClick(sp, payload.x(), payload.z(), payload.remove());
            }
        });
    }

    public static void handleRegionAction(AuthPayloads.RegionAction payload, IPayloadContext context) {
        context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer sp) {
                Regions.get().regionAction(sp, payload.action());
            }
        });
    }
}
