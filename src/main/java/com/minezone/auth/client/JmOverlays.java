package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import journeymap.api.client.impl.ClientAPI;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.model.MapPolygon;
import journeymap.api.v2.client.model.ShapeProperties;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Отрисовка границ государств на карте JourneyMap со стороны клиента
 * (addon-оверлеи JM v2). Серверный JourneyMap не требуется — регионы приходят
 * нашим пакетом RegionList, а карта JM просто показывает полигоны.
 * Заливка полупрозрачная (fillOpacity — JM игнорирует альфу в цвете),
 * сверху чёткий цветной контур.
 */
public final class JmOverlays {
    private static final Map<String, PolygonOverlay> shown = new HashMap<>();
    private static boolean warned = false;

    private JmOverlays() {
    }

    public static boolean available() {
        return ModList.get().isLoaded("journeymap");
    }

    /** Перерисовать все регионы на карте JourneyMap. */
    public static void update(List<AuthPayloads.RegionInfo> regions) {
        if (!available()) {
            return;
        }
        try {
            for (PolygonOverlay o : new ArrayList<>(shown.values())) {
                try {
                    ClientAPI.INSTANCE.remove(o);
                } catch (Throwable ignored) {
                }
            }
            shown.clear();
            for (AuthPayloads.RegionInfo r : regions) {
                List<BlockPos> pts = new ArrayList<>();
                for (int i = 0; i + 1 < r.points().size(); i += 2) {
                    pts.add(new BlockPos(r.points().get(i), 0, r.points().get(i + 1)));
                }
                if (pts.size() < 3) {
                    continue;
                }
                int rgb = r.color() & 0xFFFFFF;
                ShapeProperties sp = new ShapeProperties()
                        .setFillColor((0xFF << 24) | rgb)
                        .setFillOpacity(0.35f)
                        .setStrokeColor((0xFF << 24) | rgb)
                        .setStrokeOpacity(1.0f)
                        .setStrokeWidth(2.5f);
                PolygonOverlay o = new PolygonOverlay(MinezoneAuth.MODID, Level.OVERWORLD,
                        sp, new MapPolygon(pts));
                o.setLabel(r.name());
                o.setOverlayGroupName("Государства");
                o.setActiveUIs(Context.UI.Minimap, Context.UI.Fullscreen);
                ClientAPI.INSTANCE.show(o);
                shown.put(r.name(), o);
            }
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                MinezoneAuth.LOGGER.warn("Minezone: не удалось отобразить границы на JourneyMap", t);
            }
        }
    }
}
