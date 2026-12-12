package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import journeymap.api.client.impl.ClientAPI;
import journeymap.api.v2.client.display.Context;
import journeymap.api.v2.client.display.PolygonOverlay;
import journeymap.api.v2.client.event.FullscreenDisplayEvent;
import journeymap.api.v2.client.event.FullscreenMapEvent;
import journeymap.api.v2.client.fullscreen.IFullscreen;
import journeymap.api.v2.client.fullscreen.ThemeButtonDisplay;
import journeymap.api.v2.client.model.MapPolygon;
import journeymap.api.v2.client.model.ShapeProperties;
import journeymap.api.v2.common.event.ClientEventRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * Редактор границы региона прямо на полноэкранной карте JourneyMap (JM addon).
 * Подписываемся на официальные события JM v2 (ClientEventRegistry):
 * клики по карте ставят/убирают точки черновика, в тулбаре карты появляются
 * кнопки «Завершить»/«Отмена», сам черновик рисуется поверх карты золотым
 * контуром с точками. Работает только при активном черновике (draft).
 */
public final class JmRegionEditor {
    private static final int GOLD = 0xFFFFDC3C;
    private static final List<PolygonOverlay> shown = new ArrayList<>();
    private static IFullscreen fullscreen;
    private static boolean subscribed;

    private JmRegionEditor() {
    }

    /** Подписаться на события JourneyMap (один раз; только если JM загружен). */
    public static void ensure() {
        if (subscribed || !JmOverlays.available()) {
            return;
        }
        subscribed = true;
        try {
            ClientEventRegistry.FULLSCREEN_MAP_CLICK_EVENT.subscribe(MinezoneAuth.MODID, JmRegionEditor::onClick);
            ClientEventRegistry.ADDON_BUTTON_DISPLAY_EVENT.subscribe(MinezoneAuth.MODID, JmRegionEditor::onButtonDisplay);
        } catch (Throwable t) {
            MinezoneAuth.LOGGER.warn("Minezone: не удалось подписаться на события JourneyMap", t);
        }
    }

    /** Клик по полноэкранной карте JM: ЛКМ — точка, ПКМ — убрать последнюю. */
    private static void onClick(FullscreenMapEvent.ClickEvent e) {
        if (ClientRegions.currentDraft() == null || e.getStage() != FullscreenMapEvent.Stage.PRE) {
            return;
        }
        int btn = e.getButton();
        if (btn == 0 || btn == 1) {
            if (e.isCancellable()) {
                e.cancel();
            }
            BlockPos loc = e.getLocation();
            PacketDistributor.sendToServer(new AuthPayloads.RegionPoint(loc.getX(), loc.getZ(), btn == 1));
        }
    }

    /** Кнопки «Завершить»/«Отмена» в тулбаре карты JM, пока активен черновик. */
    private static void onButtonDisplay(FullscreenDisplayEvent.AddonButtonDisplayEvent e) {
        if (ClientRegions.currentDraft() == null) {
            return;
        }
        fullscreen = e.getFullscreen();
        ThemeButtonDisplay tbd = e.getThemeButtonDisplay();
        try {
            tbd.addThemeButton("§a✔ Завершить", "Готово: сохранить границу", icon("jm_done"),
                    b -> PacketDistributor.sendToServer(new AuthPayloads.RegionAction("done")));
            tbd.addThemeButton("§c✖ Отмена", "Отменить создание границы", icon("jm_cancel"),
                    b -> PacketDistributor.sendToServer(new AuthPayloads.RegionAction("cancel")));
        } catch (Throwable t) {
            MinezoneAuth.LOGGER.warn("Minezone: не удалось добавить кнопки на карту JourneyMap", t);
        }
    }

    private static ResourceLocation icon(String name) {
        return ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, name);
    }

    /** Перерисовать черновик на карте JM: золотой контур + точки. */
    public static void updateDraft(AuthPayloads.RegionDraft draft) {
        clear();
        if (draft == null || draft.points().size() < 2) {
            return;
        }
        try {
            List<Integer> pts = draft.points();
            int n = pts.size() / 2;
            int segs = n >= 3 ? n : n - 1; // при >=3 точек контур замыкается
            for (int i = 0; i < segs; i++) {
                int x1 = pts.get(i * 2), z1 = pts.get(i * 2 + 1);
                int x2 = pts.get(((i + 1) % n) * 2), z2 = pts.get(((i + 1) % n) * 2 + 1);
                addSegment(x1, z1, x2, z2);
            }
            for (int i = 0; i < n; i++) {
                addPoint(pts.get(i * 2), pts.get(i * 2 + 1));
            }
        } catch (Throwable t) {
            MinezoneAuth.LOGGER.warn("Minezone: не удалось нарисовать черновик на JourneyMap", t);
        }
    }

    /** Тонкий золотой отрезок между двумя точками (узкий четырёхугольник). */
    private static void addSegment(int x1, int z1, int x2, int z2) {
        double dx = x2 - x1, dz = z2 - z1;
        double len = Math.max(1.0, Math.sqrt(dx * dx + dz * dz));
        double px = -dz / len * 1.25, pz = dx / len * 1.25;
        List<BlockPos> quad = new ArrayList<>();
        quad.add(new BlockPos((int) Math.round(x1 + px), 0, (int) Math.round(z1 + pz)));
        quad.add(new BlockPos((int) Math.round(x1 - px), 0, (int) Math.round(z1 - pz)));
        quad.add(new BlockPos((int) Math.round(x2 - px), 0, (int) Math.round(z2 - pz)));
        quad.add(new BlockPos((int) Math.round(x2 + px), 0, (int) Math.round(z2 + pz)));
        ShapeProperties sp = new ShapeProperties()
                .setFillColor(GOLD)
                .setFillOpacity(0.9f)
                .setStrokeColor(GOLD)
                .setStrokeOpacity(1f)
                .setStrokeWidth(1.5f);
        show(new MapPolygon(quad), sp);
    }

    /** Золотой квадратик-точка. */
    private static void addPoint(int x, int z) {
        List<BlockPos> sq = new ArrayList<>();
        sq.add(new BlockPos(x - 2, 0, z - 2));
        sq.add(new BlockPos(x + 2, 0, z - 2));
        sq.add(new BlockPos(x + 2, 0, z + 2));
        sq.add(new BlockPos(x - 2, 0, z + 2));
        ShapeProperties sp = new ShapeProperties()
                .setFillColor(GOLD)
                .setFillOpacity(1f)
                .setStrokeColor(0xFF202020)
                .setStrokeOpacity(1f)
                .setStrokeWidth(1.5f);
        show(new MapPolygon(sq), sp);
    }

    private static void show(MapPolygon poly, ShapeProperties sp) {
        PolygonOverlay o = new PolygonOverlay(MinezoneAuth.MODID, Level.OVERWORLD, sp, poly);
        o.setOverlayGroupName("Черновик границы");
        o.setDisplayOrder(1000);
        o.setActiveUIs(Context.UI.Fullscreen, Context.UI.Minimap);
        ClientAPI.INSTANCE.show(o);
        shown.add(o);
    }

    /** Убрать все оверлеи черновика с карты JM. */
    public static void clear() {
        for (PolygonOverlay o : new ArrayList<>(shown)) {
            try {
                ClientAPI.INSTANCE.remove(o);
            } catch (Throwable ignored) {
            }
        }
        shown.clear();
    }

    /** Закрыть полноэкранную карту JM после done/cancel (черновика больше нет). */
    public static void closeIfActive() {
        if (fullscreen != null && ClientRegions.currentDraft() == null) {
            try {
                fullscreen.close();
            } catch (Throwable ignored) {
            }
            fullscreen = null;
        }
    }
}
