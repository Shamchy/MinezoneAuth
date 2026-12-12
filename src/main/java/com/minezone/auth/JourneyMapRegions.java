package com.minezone.auth;

import journeymap.api.server.ServerOverlayAPI;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.server.overlay.OverlayPolygon;
import journeymap.api.v2.server.overlay.OverlayPoints;
import journeymap.api.v2.server.overlay.OverlayShapeProps;
import journeymap.api.v2.server.overlay.ServerPolygon;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Отправка границ государств игрокам с JourneyMap через официальный server-overlay API.
 * Требует JourneyMap на сервере (он же приносит api и сетевую библиотеку в своих вложенных jar).
 * Клиенты без JourneyMap просто не увидят границ на карте — остальное работает.
 */
public final class JourneyMapRegions {
    private static final String GROUP = "minezone_regions";
    private static boolean warned = false;

    private JourneyMapRegions() {
    }

    public static boolean available() {
        return ModList.get().isLoaded("journeymap");
    }

    /** Отправить все регионы одному игроку. */
    public static void pushTo(ServerPlayer sp) {
        if (!available()) {
            return;
        }
        try {
            List<Regions.Region> list = Regions.get().all();
            if (list.isEmpty()) {
                ServerOverlayAPI.INSTANCE.clearAll(sp, GROUP);
                return;
            }
            ServerPolygon[] polys = new ServerPolygon[list.size()];
            for (int i = 0; i < list.size(); i++) {
                polys[i] = toPolygon(list.get(i));
            }
            ServerOverlayAPI.INSTANCE.show(sp, GROUP, polys);
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                MinezoneAuth.LOGGER.warn("Minezone: не удалось отправить границы в JourneyMap", t);
            }
        }
    }

    /** Разослать всем игрокам онлайн. */
    public static void pushAll() {
        if (!available()) {
            return;
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return;
        }
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            pushTo(sp);
        }
    }

    private static ServerPolygon toPolygon(Regions.Region r) {
        List<Long> pts = new ArrayList<>();
        for (int i = 0; i < r.points.size(); i += 2) {
            pts.add(((long) r.points.get(i) << 32) | (r.points.get(i + 1) & 0xFFFFFFFFL));
        }
        int rgb = r.color & 0xFFFFFF;
        int fill = (0x30 << 24) | rgb;
        int stroke = (0xFF << 24) | rgb;
        OverlayShapeProps props = new OverlayShapeProps(
                fill, 1.0f, stroke, 3.0f, 1.0f, 0, -1, -1,
                Set.of(Context.UI.Fullscreen, Context.UI.Minimap),
                Set.of(Context.MapType.Day, Context.MapType.Night),
                r.name, r.name);
        return new ServerPolygon(r.name, Level.OVERWORLD,
                List.of(new OverlayPolygon(new OverlayPoints(pts), List.of())), props);
    }
}
