package com.minezone.auth.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.awt.AlphaComposite;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** Owns the optional-mods screen's raster, GPU texture and decoded local artwork. */
final class OptionalPanelTexture implements AutoCloseable {
    private static final int MAX_RASTER_SIDE = 3072;
    private static final int MAX_ICON_SOURCE_SIDE = 4096;
    private static final int MAX_ICON_SIDE = 512;

    private final Map<ResourceLocation, Optional<BufferedImage>> icons = new HashMap<>();
    private ResourceLocation textureId;
    private DynamicTexture texture;
    private BufferedImage raster;
    private OptionalPanel.View paintedView;
    private OptionalPanel.Layout layout;

    BufferedImage icon(ResourceLocation resource) {
        if (resource == null) return null;
        return icons.computeIfAbsent(resource, OptionalPanelTexture::loadIcon).orElse(null);
    }

    OptionalPanel.Layout draw(GuiGraphics graphics, OptionalPanel.View view, double scale, int screenWidth,
                              int screenHeight, int topInset) {
        int height = screenHeight - topInset;
        if (screenWidth <= 0 || height <= 0 || view.width() <= 0 || view.height() <= 0) return null;
        var window = Minecraft.getInstance().getWindow();
        int limit = Math.min(MAX_RASTER_SIDE, RenderSystem.maxSupportedTextureSize());
        var size = rasterSize(view.width(), view.height(), scale,
                Math.min(window.getWidth(), screenWidth * window.getGuiScale()),
                Math.min(window.getHeight(), height * window.getGuiScale()), limit);

        if (raster == null || raster.getWidth() != size.width() || raster.getHeight() != size.height()) {
            releaseTexture();
            raster = new BufferedImage(size.width(), size.height(), BufferedImage.TYPE_INT_ARGB);
        }
        if (!view.equals(paintedView)) {
            paint(view);
        }

        graphics.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        try {
            graphics.blit(textureId, 0, topInset, screenWidth, height, 0f, 0f,
                    size.width(), size.height(), size.width(), size.height());
        } finally {
            RenderSystem.disableBlend();
        }
        return layout;
    }

    record RasterSize(int width, int height) {}

    static RasterSize rasterSize(int width, int height, double scale, double physicalWidth,
                                 double physicalHeight, int limit) {
        double effectiveScale = Math.min(scale, Math.min(
                Math.min(physicalWidth, limit) / width, Math.min(physicalHeight, limit) / height));
        return new RasterSize(Math.max(1, (int) Math.round(width * effectiveScale)),
                Math.max(1, (int) Math.round(height * effectiveScale)));
    }

    private void paint(OptionalPanel.View view) {
        OptionalPanel.Layout nextLayout;
        var graphics = raster.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.Clear);
            graphics.fillRect(0, 0, raster.getWidth(), raster.getHeight());
            graphics.setComposite(AlphaComposite.SrcOver);
            graphics.scale((double) raster.getWidth() / view.width(), (double) raster.getHeight() / view.height());
            nextLayout = OptionalPanelArt.paint(graphics, view);
        } finally {
            graphics.dispose();
        }

        int width = raster.getWidth();
        int height = raster.getHeight();
        if (texture == null) {
            DynamicTexture nextTexture = new DynamicTexture(width, height, false);
            try {
                textureId = Minecraft.getInstance().getTextureManager().register("minezoneauth_optional_panel", nextTexture);
                texture = nextTexture;
            } finally {
                if (texture == null) nextTexture.close();
            }
        }
        NativeImage pixels = Objects.requireNonNull(texture.getPixels(), "Optional panel texture is closed");
        // The raster is an owned, unshared TYPE_INT_ARGB image with a contiguous pixel buffer.
        int[] argb = ((DataBufferInt) raster.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 0; x < width; x++) {
                pixels.setPixelRGBA(x, y, argbToAbgr(argb[row + x]));
            }
        }
        texture.bind();
        // Sample the smooth raster linearly and clamp at its edge on fractional GUI scales.
        pixels.upload(0, 0, 0, 0, 0, width, height, true, true, false, false);
        layout = nextLayout;
        paintedView = view;
    }

    static int argbToAbgr(int argb) {
        return (argb & 0xff00ff00) | ((argb & 0x00ff0000) >>> 16) | ((argb & 0x000000ff) << 16);
    }

    private static Optional<BufferedImage> loadIcon(ResourceLocation path) {
        var resource = Minecraft.getInstance().getResourceManager().getResource(path);
        if (resource.isEmpty()) return Optional.empty();
        try (var input = resource.get().open(); var image = new MemoryCacheImageInputStream(input)) {
            var readers = ImageIO.getImageReaders(image);
            if (!readers.hasNext()) return Optional.empty();
            var reader = readers.next();
            try {
                reader.setInput(image, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width > MAX_ICON_SOURCE_SIDE || height > MAX_ICON_SOURCE_SIDE) return Optional.empty();

                var parameters = reader.getDefaultReadParam();
                Rectangle region = iconRegion(path.getPath(), width, height);
                parameters.setSourceRegion(region);
                int step = Math.ceilDiv(Math.max(region.width, region.height), MAX_ICON_SIDE);
                parameters.setSourceSubsampling(step, step, 0, 0);
                return Optional.ofNullable(reader.read(0, parameters));
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    static Rectangle iconRegion(String path, int width, int height) {
        // Preserve the normalized UV crops used by the original optional-mods screen.
        if (path.endsWith("/moreoverlays.png")) {
            int left = Math.round(width * (12f / 800));
            int right = Math.min(width, Math.max(left + 1, Math.round(width * (237f / 800))));
            return new Rectangle(left, 0, right - left, height);
        }
        if (path.endsWith("/farmersdelight.png")) {
            return new Rectangle(0, 0, Math.max(1, Math.round(width * (40f / 136))), height);
        }
        return new Rectangle(0, 0, width, height);
    }

    private void releaseTexture() {
        if (textureId != null) {
            Minecraft.getInstance().getTextureManager().release(textureId);
            textureId = null;
            texture = null;
        }
        if (raster != null) {
            raster.flush();
            raster = null;
        }
        paintedView = null;
        layout = null;
    }

    @Override
    public void close() {
        releaseTexture();
        icons.values().forEach(icon -> icon.ifPresent(BufferedImage::flush));
        icons.clear();
    }
}
