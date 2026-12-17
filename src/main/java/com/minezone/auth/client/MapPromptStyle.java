package com.minezone.auth.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;

import java.lang.reflect.Method;
import java.util.Map;

/** Optional UI Kit primitives for the three-way prompt, which the two-action API cannot represent. */
record MapPromptStyle(Method paint, Method palette, Method button) {
    static MapPromptStyle lookup() {
        try {
            var ui = Class.forName("ru.minezone.uikit.client.MineZoneUi", false, MapPromptStyle.class.getClassLoader());
            return new MapPromptStyle(ui.getMethod("paint", GuiGraphics.class, String.class,
                    int.class, int.class, int.class, int.class), ui.getMethod("palette"),
                    ui.getMethod("button", Button.class, boolean.class));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    boolean window(GuiGraphics graphics, int x, int y, int w, int h, int width, int height, boolean menu) {
        try {
            if (menu) paint.invoke(null, graphics, "background", 0, 0, width, height);
            paint.invoke(null, graphics, "window", x, y, w, h);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
        }
    }

    boolean surface(GuiGraphics g, String part, int x, int y, int w, int h) {
        try {
            paint.invoke(null, g, part, x, y, w, h);
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
        }
    }

    // Calendar themes are automatic. Keep the standard updater when the player uses the default base.
    boolean standardUpdateTheme() {
        int base = color("base", 0xfb100f21);
        if (base == 0xfb100f21) return true;
        if (base != 0xfc0a1824 && base != 0xff131521 && base != 0xfffff6f6) return false;
        try {
            var kit = Class.forName("ru.minezone.uikit.MineZoneUiKit", false, MapPromptStyle.class.getClassLoader());
            Object settings = kit.getMethod("settings").invoke(null);
            return settings.getClass().getMethod("baseTheme").invoke(settings) instanceof Enum<?> theme
                    && "DARK".equals(theme.name());
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return false;
        }
    }

    int color(String key, int fallback) {
        try {
            return palette.invoke(null) instanceof Map<?, ?> colors && colors.get(key) instanceof Integer color
                    ? color : fallback;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return fallback;
        }
    }

    Button button(Button original, boolean primary) {
        try {
            return (Button) button.invoke(null, original, primary);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return original;
        }
    }
}
