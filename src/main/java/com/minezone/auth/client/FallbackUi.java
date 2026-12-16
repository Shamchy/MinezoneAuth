package com.minezone.auth.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** The built-in updater must render even when UI Kit is missing or being replaced. */
final class FallbackUi {
    static final int MINT = 0xFF58F5C6;
    static final int WARNING = 0xFFFFCF84;
    static final int ERROR = 0xFFFFA29C;
    private static final int TEXT = 0xFFF0F6FF;
    private static final int BASE = 0xFF0B1422;

    private FallbackUi() {}

    // Two stepped corners keep every edge aligned to the logical pixel grid.
    private static void plate(GuiGraphics g, int x, int y, int w, int h, int top, int bottom) {
        g.fill(x + 3, y, x + w - 3, y + 1, top);
        g.fill(x + 1, y + 1, x + w - 1, y + 3, top);
        g.fillGradient(x, y + 3, x + w, y + h - 3, top, bottom);
        g.fill(x + 1, y + h - 3, x + w - 1, y + h - 1, bottom);
        g.fill(x + 3, y + h - 1, x + w - 3, y + h, bottom);
    }

    static void window(GuiGraphics g, Font font, int width, int height, int top, int w, int h,
                       String title, int status) {
        int left = (width - w) / 2;
        g.fillGradient(0, 0, width, height, 0xFF101F31, 0xFF060C15);
        plate(g, left - 3, top + 2, w + 6, h + 4, 0x33000000, 0x40000000);
        plate(g, left - 1, top + 1, w + 2, h + 2, 0xFF030912, 0xFF020710);
        plate(g, left, top, w, h, 0xFF516B84, 0xFF233449);
        plate(g, left + 1, top + 1, w - 2, h - 2, 0xFF1B2C40, BASE);
        g.fillGradient(left + 2, top + 2, left + w - 2, top + 22, 0xFF283F55, 0xFF1E3045);
        g.fill(left + 1, top + 22, left + w - 1, top + 23, 0xFF0B1624);
        g.fill(left + 1, top + 23, left + w - 1, top + 24, 0xFF2A4055);
        cube(g, left + 11, top + 5);
        g.drawString(font, title, (width - font.width(title)) / 2, top + 8, TEXT, false);
        // Status is echoed in the form copy. Colour alone never carries an instruction.
        int x = left + w - 17, y = top + 12;
        plate(g, x - 5, y - 5, 10, 10, status & 0xFFFFFF | 0x20000000, status & 0xFFFFFF | 0x0C000000);
        g.fill(x - 3, y - 3, x + 3, y + 3, 0xFF0A1421);
        g.fill(x - 2, y - 2, x + 2, y + 2, status);
        g.fill(x - 1, y - 2, x + 1, y - 1, 0xDDFFFFFF);
    }

    private static void cube(GuiGraphics g, int x, int y) {
        for (int i = 0; i < 3; i++) {
            int offset = 2 * i;
            g.fill(x + 4 - offset, y + i, x + 8 + offset, y + i + 1, 0xFFB4FFE9);
            g.fill(x + offset, y + 3 + i, x + offset + 2, y + 10 + i, MINT);
            g.fill(x + 10 - offset, y + 3 + i, x + 12 - offset, y + 10 + i, 0xFF23AA98);
            if (i < 2) g.fill(x + 2 + offset, y + 3 + i, x + 10 - offset, y + 4 + i, 0xFF8BFDDD);
        }
    }

    static void recess(GuiGraphics g, int x, int y, int w, int h, boolean focus) {
        plate(g, x, y, w, h, focus ? MINT : 0xFF415972, focus ? MINT : 0xFF55718B);
        plate(g, x + 1, y + 1, w - 2, h - 2, 0xFF050C16, 0xFF101D2D);
    }

    static EditBox input(Font font, int x, int y, int w, Component title) {
        return new EditBox(font, x, y, w, 20, title) {
            @Override public int getInnerWidth() { return getWidth() - 8; }

            @Override public void renderWidget(GuiGraphics g, int mx, int my, float delta) {
                recess(g, getX(), getY(), getWidth(), getHeight(), isFocused());
                // Keep vanilla's hit testing, cursor and selection padding.
                g.pose().pushPose();
                try {
                    g.pose().translate(4, 6, 0);
                    setBordered(false);
                    super.renderWidget(g, mx, my, delta);
                } finally {
                    setBordered(true);
                    g.pose().popPose();
                }
            }
        };
    }

    static Button button(Font font, Component label, int x, int y, int w, boolean primary, Runnable press) {
        return new Button(x, y, w, 20, label, ignored -> press.run(), message -> message.get()) {
            @Override public void renderWidget(GuiGraphics g, int mx, int my, float delta) {
                int left = getX(), top = getY();
                boolean hot = active && isHoveredOrFocused();
                boolean bright = active && primary;
                if (active && isFocused()) plate(g, left - 1, top - 1, w + 2, 22, TEXT, TEXT);
                plate(g, left, top, w, 20, bright ? 0xFFBAFFEC : hot ? MINT : 0xFF506981,
                        bright ? 0xFF157669 : 0xFF070F1A);
                int light = bright ? (hot ? 0xFFACFFE7 : 0xFF7BFCD8) : hot ? 0xFF405E77 : 0xFF2F465E;
                int dark = bright ? (hot ? 0xFF69FBD1 : MINT) : hot ? 0xFF293F54 : 0xFF213349;
                plate(g, left + 1, top + 1, w - 2, 17, active ? light : 0xFF192A3C, active ? dark : 0xFF152437);
                int ink = !active ? 0xFF8EA5BB : bright ? 0xFF062C2A : TEXT;
                Component displayedLabel = getMessage();
                g.drawString(font, displayedLabel, left + (w - font.width(displayedLabel)) / 2, top + 5, ink, false);
            }
        };
    }
}
