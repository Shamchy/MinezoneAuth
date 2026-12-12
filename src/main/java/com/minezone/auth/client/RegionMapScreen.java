package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * Экран-редактор границы региона: фон карты рисуем САМИ из данных клиентского
 * мира (цвет каждого блока берём у Minecraft) — не зависит от JourneyMap,
 * карта всегда полная и без обрывов. Сверху — регионы и точки черновика.
 * ПКМ — добавить точку, ЛКМ — убрать ближайшую, +/− — масштаб.
 */
public final class RegionMapScreen extends Screen {
    private static final ResourceLocation TEX = ResourceLocation.fromNamespaceAndPath(MinezoneAuth.MODID, "region_map");

    public static RegionMapScreen instance;

    private final List<AuthPayloads.RegionInfo> regions;
    private AuthPayloads.RegionDraft draft;

    private int zoom = 1; // 256 блоков на сторону от центра
    private int areaMinX, areaMinZ, areaBlocks;
    private int viewX, viewY, viewW, viewH;
    private int texW, texH;
    private DynamicTexture texture;
    private long lastBuild = 0;

    public RegionMapScreen(AuthPayloads.RegionDraft draft, List<AuthPayloads.RegionInfo> regions) {
        super(Component.literal("Граница: " + draft.name()));
        this.draft = draft;
        this.regions = new ArrayList<>(regions);
        instance = this;
    }

    @Override
    protected void init() {
        viewX = 10;
        viewW = Math.max(100, width - 20);
        viewY = 44;
        viewH = Math.max(100, height - 96);
        addRenderableWidget(Button.builder(Component.literal("§a✔ Завершить"), b -> sendAction("done"))
                .bounds(width / 2 - 105, height - 42, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("§c✖ Отмена"), b -> sendAction("cancel"))
                .bounds(width / 2 + 5, height - 42, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("§e−"), b -> setZoom(zoom * 2))
                .bounds(width - 64, 44, 24, 20).build());
        addRenderableWidget(Button.builder(Component.literal("§e+"), b -> setZoom(zoom / 2))
                .bounds(width - 36, 44, 24, 20).build());
        buildBackground();
    }

    public void onDraftUpdated(AuthPayloads.RegionDraft d) {
        draft = (d.name().isEmpty() && d.points().isEmpty()) ? null : d;
    }

    private void sendAction(String a) {
        PacketDistributor.sendToServer(new AuthPayloads.RegionAction(a));
    }

    private void setZoom(int z) {
        zoom = Math.max(1, Math.min(4, z));
        buildBackground();
    }

    @Override
    public void tick() {
        if (draft == null) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.screen == this) {
                mc.setScreen(null);
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBuild > 2500 && (texture == null || playerFar())) {
            buildBackground();
        }
    }

    private boolean playerFar() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return false;
        }
        BlockPos p = mc.player.blockPosition();
        double margin = areaBlocks * 0.25;
        return p.getX() < areaMinX + margin || p.getX() > areaMinX + areaBlocks - margin
                || p.getZ() < areaMinZ + margin || p.getZ() > areaMinZ + areaBlocks - margin;
    }

    /**
     * Построить фон-карту самим из данных клиентского мира — как ванильные карты:
     * усреднение цветов блоков, биомные оттенки (трава/листья/вода), затенение по высоте.
     * Вне загруженных чанков — цвет неразведанной воды (не чёрный).
     */
    private void buildBackground() {
        lastBuild = System.currentTimeMillis();
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (mc.player == null || level == null) {
            return;
        }
        BlockPos p = mc.player.blockPosition();
        // Реальный радиус загруженных чанков (по настройкам клиента)
        int viewChunks = 6;
        for (int r = 2; r <= 32; r++) {
            if (!level.hasChunk((p.getX() >> 4) + r, p.getZ() >> 4)
                    || !level.hasChunk(p.getX() >> 4, (p.getZ() >> 4) + r)) {
                break;
            }
            viewChunks = r;
        }
        int half = Math.min(zoom * 256, Math.max(96, viewChunks * 16 - 8));
        areaMinX = p.getX() - half;
        areaMinZ = p.getZ() - half;
        areaBlocks = half * 2;
        int factor = 2; // сглаживание: 1 пиксель = factor×factor блоков
        int size = areaBlocks / factor;
        NativeImage img = new NativeImage(size, size, false);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        try {
            for (int dx = 0; dx < size; dx++) {
                for (int dz = 0; dz < size; dz++) {
                    int bx0 = areaMinX + dx * factor;
                    int bz0 = areaMinZ + dz * factor;
                    int rSum = 0, gSum = 0, bSum = 0, cnt = 0;
                    for (int ox = 0; ox < factor; ox++) {
                        for (int oz = 0; oz < factor; oz++) {
                            int bx = bx0 + ox, bz = bz0 + oz;
                            if (!level.hasChunk(bx >> 4, bz >> 4)) {
                                continue;
                            }
                            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
                            pos.set(bx, y, bz);
                            BlockState st = level.getBlockState(pos);
                            int rgb;
                            int tint = mc.getBlockColors().getColor(st, level, pos, 0);
                            if (tint != -1 && tint != 0xFFFFFFFF) {
                                rgb = tint;
                            } else {
                                rgb = st.getMapColor(level, pos).col;
                            }
                            float f = Math.max(0.62f, Math.min(1.18f, 0.72f + (y - 62) * 0.0032f));
                            rSum += Math.min(255, (int) (((rgb >> 16) & 0xFF) * f));
                            gSum += Math.min(255, (int) (((rgb >> 8) & 0xFF) * f));
                            bSum += Math.min(255, (int) ((rgb & 0xFF) * f));
                            cnt++;
                        }
                    }
                    int r, g, b;
                    if (cnt == 0) {
                        r = 30;
                        g = 42;
                        b = 56; // неразведанная вода
                    } else {
                        r = rSum / cnt;
                        g = gSum / cnt;
                        b = bSum / cnt;
                    }
                    img.setPixelRGBA(dx, dz, (0xFF << 24) | (b << 16) | (g << 8) | r);
                }
            }
        } catch (Throwable t) {
            MinezoneAuth.LOGGER.warn("Minezone: не удалось построить фон карты", t);
            img.close();
            return;
        }
        applyTile(img);
    }

    private void applyTile(NativeImage img) {
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.screen != this) {
                img.close();
                return;
            }
            try {
                TextureManager tm = mc.getTextureManager();
                if (texture != null) {
                    tm.release(TEX);
                    texture = null;
                }
                texW = img.getWidth();
                texH = img.getHeight();
                texture = new DynamicTexture(img);
                tm.register(TEX, texture);
                texture.upload();
            } catch (Throwable t) {
                img.close();
            }
        });
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        if (texture != null && texW > 0 && texH > 0) {
            g.blit(TEX, viewX, viewY, 0, 0, viewW, viewH, texW, texH);
        } else {
            g.fill(viewX, viewY, viewX + viewW, viewY + viewH, 0xE610161E);
            drawGrid(g);
            g.drawCenteredString(font, "§7Построение карты…", viewX + viewW / 2, viewY + viewH / 2 - 8, 0xFFFFFFFF);
        }
        for (AuthPayloads.RegionInfo r : regions) {
            int rgb = r.color() & 0xFFFFFF;
            drawPolygon(g, r.points(), (0xC0 << 24) | rgb, false);
        }
        if (draft != null) {
            drawPolygon(g, draft.points(), 0xFFFFFF55, true);
            for (int i = 0; i + 1 < draft.points().size(); i += 2) {
                int x = sx(draft.points().get(i));
                int y = sy(draft.points().get(i + 1));
                g.fill(x - 3, y - 3, x + 3, y + 3, 0xFFFFDC3C);
                g.fill(x - 1, y - 1, x + 1, y + 1, 0xFF000000);
            }
        }
        String hint = "ПКМ — точка, ЛКМ — убрать ближайшую, +/− — масштаб, /rmap — открыть снова";
        g.drawCenteredString(font, hint, width / 2, height - 62, 0xFFDDDDDD);
        if (draft != null) {
            g.drawCenteredString(font, "§eГраница: §f" + draft.name() + " §e— точек: §f" + (draft.points().size() / 2),
                    width / 2, viewY - 26, 0xFFFFFFFF);
        }
    }

    /** Сетка чанков, когда JourneyMap недоступен. */
    private void drawGrid(GuiGraphics g) {
        for (int bx = ((areaMinX >> 4) + 1) << 4; bx < areaMinX + areaBlocks; bx += 16) {
            g.vLine(sx(bx), viewY, viewY + viewH, 0x40333355);
        }
        for (int bz = ((areaMinZ >> 4) + 1) << 4; bz < areaMinZ + areaBlocks; bz += 16) {
            g.hLine(viewX, viewX + viewW, sy(bz), 0x40333355);
        }
    }

    private void drawPolygon(GuiGraphics g, List<Integer> pts, int color, boolean dashed) {
        int n = pts.size() / 2;
        if (n < 2) {
            return;
        }
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            if (i == n - 1 && n < 3) {
                break;
            }
            double x1 = pts.get(i * 2), z1 = pts.get(i * 2 + 1);
            double x2 = pts.get(j * 2), z2 = pts.get(j * 2 + 1);
            double len = Math.max(Math.abs(x2 - x1), Math.abs(z2 - z1));
            int steps = Math.max(1, (int) (len / 4.0));
            for (int s = 0; s < steps; s++) {
                double t = s / (double) steps;
                int x = (int) (sx(x1 + (x2 - x1) * t));
                int y = (int) (sy(z1 + (z2 - z1) * t));
                if (dashed && s % 3 != 0) {
                    continue;
                }
                g.fill(x - 1, y - 1, x + 2, y + 2, color);
            }
        }
    }

    private int sx(double bx) {
        return viewX + (int) ((bx - areaMinX) * viewW / (double) areaBlocks);
    }

    private int sy(double bz) {
        return viewY + (int) ((bz - areaMinZ) * viewH / (double) areaBlocks);
    }

    private int wx(double mx) {
        return areaMinX + (int) ((mx - viewX) * areaBlocks / (double) viewW);
    }

    private int wz(double my) {
        return areaMinZ + (int) ((my - viewY) * areaBlocks / (double) viewH);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (super.mouseClicked(mx, my, button)) {
            return true;
        }
        if (draft == null || mx < viewX || mx > viewX + viewW || my < viewY || my > viewY + viewH) {
            return false;
        }
        if (button == 1) { // ПКМ — добавить точку
            PacketDistributor.sendToServer(new AuthPayloads.RegionPoint(wx(mx), wz(my), false));
            return true;
        }
        if (button == 0) { // ЛКМ — убрать ближайшую точку
            int[] near = nearestPoint(mx, my);
            if (near != null) {
                PacketDistributor.sendToServer(new AuthPayloads.RegionPoint(near[0], near[1], true));
                return true;
            }
        }
        return false;
    }

    private int[] nearestPoint(double mx, double my) {
        if (draft == null) {
            return null;
        }
        int best = -1;
        double bestDist = 12 * 12;
        for (int i = 0; i + 1 < draft.points().size(); i += 2) {
            double dx = sx(draft.points().get(i)) - mx;
            double dy = sy(draft.points().get(i + 1)) - my;
            double d = dx * dx + dy * dy;
            if (d <= bestDist) {
                bestDist = d;
                best = i;
            }
        }
        return best < 0 ? null : new int[]{draft.points().get(best), draft.points().get(best + 1)};
    }

    @Override
    public void onClose() {
        instance = null;
        Minecraft mc = Minecraft.getInstance();
        if (texture != null) {
            try {
                mc.getTextureManager().release(TEX);
            } catch (Throwable ignored) {
            }
            texture = null;
        }
        super.onClose();
    }
}
