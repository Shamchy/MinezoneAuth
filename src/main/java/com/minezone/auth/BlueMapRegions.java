package com.minezone.auth;

import com.flowpowered.math.vector.Vector2d;
import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;
import de.bluecolored.bluemap.api.markers.ExtrudeMarker;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Shape;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.Collection;

/**
 * Отрисовка границ государств на онлайн-карте BlueMap (если мод установлен на сервере).
 * Все ссылки на BlueMap изолированы здесь и вызываются только после проверки наличия мода.
 */
public final class BlueMapRegions {
    private static final String SET_ID = "minezone_regions";
    private static boolean listenerRegistered = false;
    private static boolean warned = false;

    private BlueMapRegions() {
    }

    public static boolean available() {
        return ModList.get().isLoaded("bluemap");
    }

    /** Вызвать один раз при старте сервера — регистрирует слушателя готовности BlueMap. */
    public static void init() {
        if (!available() || listenerRegistered) {
            return;
        }
        listenerRegistered = true;
        try {
            BlueMapAPI.onEnable(BlueMapRegions::refresh);
        } catch (Throwable t) {
            MinezoneAuth.LOGGER.warn("Minezone: BlueMap не готов для границ", t);
        }
    }

    /** Обновить границы после изменения регионов. */
    public static void update() {
        if (!available()) {
            return;
        }
        try {
            BlueMapAPI.getInstance().ifPresent(BlueMapRegions::refresh);
        } catch (Throwable ignored) {
        }
    }

    private static void refresh(BlueMapAPI api) {
        try {
            Collection<BlueMapMap> maps;
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                maps = api.getWorld(server.overworld())
                        .map(BlueMapWorld::getMaps)
                        .orElse(api.getMaps());
            } else {
                maps = api.getMaps();
            }
            int count = Regions.get().all().size();
            for (BlueMapMap map : maps) {
                MarkerSet set = map.getMarkerSets().get(SET_ID);
                if (set == null) {
                    set = new MarkerSet("Государства");
                    map.getMarkerSets().put(SET_ID, set);
                }
                set.getMarkers().clear();
                for (Regions.Region r : Regions.get().all()) {
                    if (r.points.size() < 6) {
                        continue;
                    }
                    Vector2d[] pts = new Vector2d[r.points.size() / 2];
                    for (int i = 0; i < pts.length; i++) {
                        pts[i] = new Vector2d(r.points.get(i * 2), r.points.get(i * 2 + 1));
                    }
                    int rgb = r.color & 0xFFFFFF;
                    ExtrudeMarker marker = ExtrudeMarker.builder()
                            .position(0.0, 0.0, 0.0)
                            .label(r.name)
                            .shape(new Shape(pts), -64f, 320f)
                            .lineColor(new Color(rgb, 1.0f))
                            .fillColor(new Color(rgb, 0.35f))
                            .depthTestEnabled(false)
                            .build();
                    set.getMarkers().put(r.name, marker);
                }
                MinezoneAuth.LOGGER.info("Minezone: границы на BlueMap обновлены (карта={}, регионов={})",
                        map.getId(), count);
            }
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                MinezoneAuth.LOGGER.warn("Minezone: не удалось обновить границы на BlueMap", t);
            }
        }
    }
}
