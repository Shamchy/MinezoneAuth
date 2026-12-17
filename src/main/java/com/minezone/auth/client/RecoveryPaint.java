package com.minezone.auth.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** Rasterizes the recovery chrome independently of the mod being installed. */
final class RecoveryPaint {
    static final int INK = 0xFFF1F9FF;
    static final int MUTED = 0xFFACC6D6;
    static final int LINE = 0xFF344D60;
    static final int MINT = 0xFF6DF1CF;
    private static final int FOCUS = 0xFFFFDB7D;

    private final LinkedHashMap<Stamp, ResourceLocation> textures = new LinkedHashMap<>(64, .75f, true);
    private int scale;
    private boolean unavailable;
    private String family;

    boolean window(GuiGraphics g, int x, int y, int w, int h, int footer, int status) {
        return stamp(g, x, y, w, h, List.of("window", footer, status), a -> {
            rounded(a, 0, 0, w, h, 26, 0xFF7191A2);
            rounded(a, 1, 1, w - 2, h - 2, 24, 0xFF0D1F2F);
            if (footer > 0 && footer < h - 14) {
                rounded(a, 1, footer, w - 2, h - footer - 1, 24, 0xFF0B1D2D);
                fill(a, 1, footer, w - 2, 14, 0xFF0B1D2D);
                fill(a, 1, footer, w - 2, 1, LINE);
            }
            polygon(a, 0xFFAFFFE9, 14, 16, 21, 12, 28, 16, 21, 20);
            polygon(a, MINT, 14, 16, 21, 20, 21, 28, 14, 24);
            polygon(a, 0xFF218E83, 21, 20, 28, 16, 28, 24, 21, 28);
            rounded(a, w - 23, 18, 5, 5, 5, status);
        });
    }

    boolean pill(GuiGraphics g, int x, int y, int w, int h, int fill, int border, int radius) {
        return stamp(g, x, y, w, h, List.of(fill, border, radius), a -> {
            if (border == fill || w < 3 || h < 3) {
                rounded(a, 0, 0, w, h, radius, fill);
            } else {
                rounded(a, 0, 0, w, h, radius, border);
                rounded(a, 1, 1, w - 2, h - 2, Math.max(0, radius - 2), fill);
            }
        });
    }

    boolean button(GuiGraphics g, int x, int y, int w, int h, String label,
                   boolean primary, boolean active, boolean hovered, boolean focused) {
        return stamp(g, x, y, w, h, List.of("button", label, primary, active, hovered, focused), a -> {
            int border = focused ? FOCUS : primary && active ? MINT : 0xFF466378;
            int base = active && primary ? hovered ? 0xFF99FFE5 : MINT : hovered ? 0xFF244055 : 0xFF19374D;
            rounded(a, 0, 0, w, h, h, border);
            rounded(a, 1, 1, w - 2, h - 2, h - 2, base);
            write(a, label, 8, w - 16, h, 10, true, true,
                    !active ? MUTED : primary ? 0xFF063734 : INK);
        });
    }

    boolean text(GuiGraphics g, String text, int x, int y, int w, int h, int size,
                 boolean bold, boolean centered, int color) {
        if (text.isEmpty()) return true;
        return stamp(g, x, y, w, h, List.of(text, size, bold, centered, color),
                a -> write(a, text, 0, w, h, size, bold, centered, color));
    }

    private void write(Graphics2D g, String text, int x, int w, int h, int size,
                       boolean bold, boolean centered, int color) {
        if (w <= 0) return;
        Font face = new Font(family, bold ? Font.BOLD : Font.PLAIN, size);
        if (face.canDisplayUpTo(text) >= 0) face = new Font(Font.SANS_SERIF, face.getStyle(), size);
        g.setFont(face);
        var metrics = g.getFontMetrics();
        double advance = face.getStringBounds(text, g.getFontRenderContext()).getWidth();
        double fit = advance > w ? w / advance : 1;
        double start = centered ? x + (w - advance * fit) / 2 : x;
        g.translate(start, 0);
        g.scale(fit, 1);
        g.setColor(new Color(color, true));
        g.drawString(text, 0, (h + metrics.getAscent() - metrics.getDescent()) / 2f);
    }

    private boolean stamp(GuiGraphics g, int x, int y, int w, int h, Object key, Consumer<Graphics2D> draw) {
        if (unavailable || w <= 0 || h <= 0) return false;
        Minecraft mc = Minecraft.getInstance();
        int currentScale = (int) mc.getWindow().getGuiScale();
        // Bound both the native allocations and the texture size on unusually large displays.
        if (currentScale <= 0 || (long) w * h * currentScale * currentScale > 4_000_000) return false;
        try {
            if (scale != currentScale) {
                clear();
                scale = currentScale;
            }
            Stamp spec = new Stamp(w, h, key);
            ResourceLocation id = textures.get(spec);
            if (id == null) {
                id = raster(mc, w, h, draw);
                textures.put(spec, id);
                if (textures.size() > 48) {
                    mc.getTextureManager().release(textures.pollFirstEntry().getValue());
                }
            }
            RenderSystem.enableBlend();
            try {
                RenderSystem.defaultBlendFunc();
                g.blit(id, x, y, w, h, 0f, 0f, w * scale, h * scale, w * scale, h * scale);
            } finally {
                RenderSystem.disableBlend();
            }
            return true;
        } catch (RuntimeException | LinkageError | java.awt.AWTError failure) {
            unavailable = true;
            clear();
            System.getLogger(RecoveryPaint.class.getName()).log(System.Logger.Level.WARNING,
                    "Smooth recovery rendering is unavailable. Using Minecraft controls.", failure);
            return false;
        }
    }

    private ResourceLocation raster(Minecraft mc, int w, int h, Consumer<Graphics2D> draw) {
        if (family == null) {
            var families = List.of(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(java.util.Locale.ROOT));
            family = List.of(".AppleSystemUIFont", "Helvetica Neue", "Segoe UI", "Arial", Font.SANS_SERIF)
                    .stream().filter(families::contains).findFirst().orElse(Font.SANS_SERIF);
        }
        BufferedImage image = new BufferedImage(w * scale, h * scale, BufferedImage.TYPE_INT_ARGB);
        Graphics2D a = image.createGraphics();
        try {
            a.scale(scale, scale);
            a.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            a.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            a.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            draw.accept(a);
        } finally {
            a.dispose();
        }
        NativeImage pixels = new NativeImage(image.getWidth(), image.getHeight(), false);
        DynamicTexture texture = null;
        try {
            int[] argb = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
            for (int row = 0, i = 0; row < image.getHeight(); row++) {
                for (int col = 0; col < image.getWidth(); col++, i++) {
                    int p = argb[i];
                    pixels.setPixelRGBA(col, row, (p & 0xFF00FF00) | (p >>> 16 & 255) | (p & 255) << 16);
                }
            }
            texture = new DynamicTexture(pixels);
            texture.setFilter(true, false);
            return mc.getTextureManager().register("minezone_recovery", texture);
        } catch (RuntimeException | LinkageError failure) {
            if (texture == null) pixels.close();
            else texture.close();
            throw failure;
        }
    }

    void clear() {
        if (textures.isEmpty()) return;
        var manager = Minecraft.getInstance().getTextureManager();
        textures.values().forEach(manager::release);
        textures.clear();
    }

    private static void rounded(Graphics2D g, int x, int y, int w, int h, int diameter, int color) {
        g.setColor(new Color(color, true));
        g.fillRoundRect(x, y, w, h, diameter, diameter);
    }

    private static void fill(Graphics2D g, int x, int y, int w, int h, int color) {
        g.setColor(new Color(color, true));
        g.fillRect(x, y, w, h);
    }

    private static void polygon(Graphics2D g, int color, int x, int y, int... points) {
        var path = new Path2D.Float();
        path.moveTo(x, y);
        for (int i = 0; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
        path.closePath();
        g.setColor(new Color(color, true));
        g.fill(path);
    }

    private record Stamp(int width, int height, Object style) {}
}
