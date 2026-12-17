package com.minezone.auth.client;

import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractScrollWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import org.lwjgl.glfw.GLFW;

/** Built-in recovery UI. The updater must stay usable while the kit itself installs. */
final class RecoveryScreen extends Screen {
    private static final int ROW_HEIGHT = 22;
    private final UpdateViews.Model model;
    private final Map<Integer, List<String>> metadata;
    private final int fileStart;
    private final String fingerprint;
    private int top, left, contentWidth, panelHeight, extraHeight;
    private double verticalScale = 1;
    private final RecoveryPaint paint = new RecoveryPaint();
    private Component hoveredDetail;
    private boolean copied;
    private double fileScroll;

    RecoveryScreen(UpdateViews.Model model) {
        this(model, Map.of());
    }

    RecoveryScreen(UpdateViews.Model model, Map<Integer, List<String>> metadata) {
        super(model.title());
        this.model = model;
        this.metadata = Map.copyOf(metadata);
        var rows = model.details();
        String pin = rows.size() == 4 ? rows.get(2).getString() + rows.get(3).getString() : "";
        fingerprint = pin.matches("[0-9a-fA-F]{64}") ? pin : "";
        fileStart = model.firstFile();
    }

    private int count() { return model.details().size() - fileStart; }

    private int at(int offset) { return top + (int) Math.round(offset * verticalScale); }

    @Override public void tick() { model.onTick().run(); }
    @Override public boolean shouldCloseOnEsc() { return !model.locked(); }
    @Override public void onClose() {
        if (!model.locked() && model.secondary() != null) model.secondary().run();
    }

    @Override public void removed() {
        paint.clear();
        super.removed();
    }

    private Button button(Component label, int x, int y, int w, boolean primary, Runnable press) {
        Button emergency = FallbackUi.button(font, label, x, y, w, primary, press);
        return addRenderableWidget(new Button(x, y, w, 20, label, ignored -> press.run(), message -> message.get()) {
            @Override public void renderWidget(GuiGraphics g, int mx, int my, float delta) {
                if (!paint.button(g, getX(), getY(), getWidth(), getHeight(), getMessage().getString(),
                        primary, active, isHovered(), isFocused())) {
                    emergency.setFocused(isFocused());
                    emergency.active = active;
                    emergency.render(g, mx, my, delta);
                }
            }
        });
    }

    @Override protected void init() {
        int x = width / 2;
        contentWidth = Math.max(24, Math.min(352, width - 32));
        left = (width - contentWidth) / 2;
        boolean transfer = model.locked() && model.secondary() == null;
        extraHeight = count() > 0 && fingerprint.isEmpty() && !transfer
                ? Math.clamp(height - 240, 0, 80) : 0;
        int preferredHeight = transfer ? 96 : 224 + extraHeight;
        panelHeight = Math.min(preferredHeight, Math.max(180, height - 6));
        verticalScale = (double) panelHeight / preferredHeight;
        top = (height - panelHeight) / 2;
        boolean trust = !fingerprint.isEmpty();
        int buttonWidth = Math.min(contentWidth, Math.max(224,
                model.labels().stream().mapToInt(font::width).max().orElse(0) + 16));
        if (trust) {
            button(Component.literal("Скопировать SHA-256"), x - buttonWidth / 2, at(128), buttonWidth, false, () -> {
                minecraft.keyboardHandler.setClipboard(fingerprint);
                copied = true;
            });
        } else if (!transfer && count() > 0) {
            int listTop = at(failed() ? 124 : 82);
            var files = addRenderableWidget(new FileList(left, listTop, contentWidth - 8,
                    at(158 + extraHeight) - listTop));
            if (files.scrollbarVisible()) setInitialFocus(files);
        }
        if (model.primary() != null) {
            button(model.labels().getFirst(), x - buttonWidth / 2, at(166 + extraHeight),
                    buttonWidth, !trust, model.primary());
        }
        if (model.secondary() != null) {
            Button back = button(trust ? Component.literal("Не доверять и выйти") : model.labels().getLast(),
                    x - buttonWidth / 2, at(192 + extraHeight), buttonWidth,
                    trust || model.primary() == null, model.secondary());
            if (trust) setInitialFocus(back);
        }
    }

    private boolean failed() {
        return !model.locked() && model.primary() == null;
    }

    @Override public void renderBackground(GuiGraphics g, int mx, int my, float delta) {
        boolean trust = !fingerprint.isEmpty();
        boolean restart = model.locked() && model.secondary() != null;
        boolean failed = failed();
        String heading = trust ? "Проверка сертификата" : restart
                ? Component.translatable("minezoneauth.update.install_title").getString() : title.getString();
        int accent = failed ? FallbackUi.ERROR : trust || restart ? FallbackUi.WARNING : RecoveryPaint.MINT;
        int borderWidth = contentWidth + 24;
        int borderLeft = (width - borderWidth) / 2;
        g.fillGradient(0, 0, width, height, 0xFF112C43, 0xFF081726);
        if (paint.window(g, borderLeft, top, borderWidth, panelHeight,
                model.secondary() != null ? at(161 + extraHeight) - top : 0, accent)) {
            text(g, heading, borderLeft + 36, top + 6, borderWidth - 64, 26, 14, true, false, RecoveryPaint.INK);
        } else {
            FallbackUi.window(g, font, width, height, top, borderWidth, panelHeight, heading, accent);
        }
        if (trust) {
            row(g, 0, 35, mx, my);
            row(g, 1, 51, mx, my);
            recess(g, left, at(65), contentWidth, at(100) - at(65), false);
            for (int i = 0; i < 2; i++) {
                String hash = fingerprint.substring(i * 32, i * 32 + 32).replaceAll("(.{8})(?!$)", "$1  ");
                text(g, hash, left + 5, at(68 + 13 * i), contentWidth - 10, 13, 9, true, true, RecoveryPaint.INK);
            }
            text(g, copied ? "Отпечаток скопирован" : "Если данные различаются, выйдите",
                    left, at(105), contentWidth, 14, 9, false, true, copied ? RecoveryPaint.MINT : FallbackUi.WARNING);
            return;
        }
        var lines = font.getSplitter().splitLines(model.status().get(), contentWidth, Style.EMPTY);
        int maxLines = failed ? (at(count() > 0 ? 124 : 161) - at(32) - 2) / 11 : restart ? 1 : 2;
        for (int i = 0; i < Math.min(maxLines, lines.size()); i++) {
            text(g, lines.get(i).getString(), left, at(32) + i * 11, contentWidth, 12, 9, false, true,
                    failed ? FallbackUi.ERROR : restart ? FallbackUi.WARNING : RecoveryPaint.INK);
        }
        double progress = model.progress().getAsDouble();
        if (progress >= 0) {
            int fill = (int) Math.round(contentWidth * Math.clamp(progress, 0, 1));
            recess(g, left - 2, at(63), contentWidth + 4, 10, false);
            if (fill > 0 && !paint.pill(g, left, at(63) + 2, fill, 6, RecoveryPaint.MINT, RecoveryPaint.MINT, 6)) {
                g.fillGradient(left, at(63) + 2, left + fill, at(63) + 8, 0xFFAAFFE4, FallbackUi.MINT);
            }
        }
        if (restart) text(g, Component.translatable("minezoneauth.update.launcher").getString(),
                left, at(54), contentWidth, 13, 9, false, true, RecoveryPaint.MUTED);
        if (fileStart > 0 && !failed) row(g, 0, 69, mx, my);
    }

    @Override public void render(GuiGraphics g, int mx, int my, float delta) {
        hoveredDetail = null;
        super.render(g, mx, my, delta);
        if (hoveredDetail == null) return;
        int boxWidth = Math.min(width - 8, Math.min(320, font.width(hoveredDetail) + 14));
        var lines = font.getSplitter().splitLines(hoveredDetail, boxWidth - 14, Style.EMPTY);
        int boxHeight = 10 + lines.size() * 11;
        int x = Math.clamp(mx + 10, 4, width - boxWidth - 4);
        int y = Math.max(4, Math.min(my + 10, height - boxHeight - 4));
        if (paint.pill(g, x, y, boxWidth, boxHeight, 0xFF0B1D2D, RecoveryPaint.LINE, 10)) {
            for (int i = 0; i < lines.size(); i++)
                text(g, lines.get(i).getString(), x + 7, y + 5 + i * 11, boxWidth - 14, 11, 9, false, false, RecoveryPaint.INK);
        } else {
            setTooltipForNextRenderPass(hoveredDetail);
        }
    }

    private void recess(GuiGraphics g, int x, int y, int w, int h, boolean focus) {
        if (!paint.pill(g, x, y, w, h, 0xFF102536, focus ? 0xFFFFDB7D : RecoveryPaint.LINE, 10)) {
            FallbackUi.recess(g, x, y, w, h, focus);
        }
    }

    private void text(GuiGraphics g, String value, int x, int y, int w, int h, int size,
                      boolean bold, boolean centered, int color) {
        if (!paint.text(g, value, x, y, w, h, size, bold, centered, color)) {
            String fit = shorten(Component.literal(value), w);
            int start = centered ? x + (w - font.width(fit)) / 2 : x;
            g.drawString(font, fit, start, y + (h - font.lineHeight) / 2, color, false);
        }
    }

    private void row(GuiGraphics g, int index, int y, int mx, int my) {
        var message = model.details().get(index);
        String display = shorten(message, contentWidth);
        if (!display.equals(message.getString()) && mx >= left && mx < left + contentWidth
                && my >= at(y) && my < at(y) + 11) {
            hoveredDetail = message;
        }
        text(g, display, left, at(y) - 2, contentWidth, 13, 9, false, true, RecoveryPaint.MUTED);
    }

    private String shorten(Component message, int limit) {
        String text = message.getString();
        return font.width(text) <= limit ? text : font.plainSubstrByWidth(text, Math.max(0, limit - font.width("…"))) + "…";
    }

    private final class FileList extends AbstractScrollWidget {
        private static final int SCROLLBAR_WIDTH = 8;
        private double grabOffset = -1;

        FileList(int x, int y, int w, int h) {
            super(x, y, w, h, RecoveryScreen.this.title);
            setScrollAmount(fileScroll);
        }

        @Override protected int getInnerHeight() { return count() * ROW_HEIGHT + 2; }
        @Override protected double scrollRate() { return ROW_HEIGHT; }
        @Override public boolean scrollbarVisible() { return getMaxScrollAmount() > 0; }
        @Override protected int getMaxScrollAmount() { return Math.max(0, getInnerHeight() - getHeight()); }

        @Override protected void setScrollAmount(double amount) {
            super.setScrollAmount(amount);
            fileScroll = scrollAmount();
        }

        @Override protected void updateWidgetNarration(NarrationElementOutput output) {
            output.add(NarratedElementType.TITLE, getMessage());
        }

        @Override protected void renderBackground(GuiGraphics g) {
            recess(g, getX(), getY(), getWidth(), getHeight(), isFocused());
        }

        @Override protected void renderContents(GuiGraphics g, int mx, int my, float delta) {
            double scroll = scrollAmount();
            int start = (int) (scroll / ROW_HEIGHT);
            int end = Math.min(count(), (int) Math.ceil((scroll + getHeight()) / ROW_HEIGHT));
            for (int i = start; i < end; i++) {
                int index = fileStart + i;
                int y = getY() + 1 + i * ROW_HEIGHT;
                int x = getX() + 6;
                if (i > 0) g.fill(x, y, getRight() - 6, y + 1, 0xFF36536C);
                var icon = model.icons().get(index);
                if (icon != null) g.blit(icon, x, y + 3, 16, 16, 0f, 0f, 256, 256, 256, 256);
                if (!model.icons().isEmpty()) x += 21;
                var message = model.details().get(index);
                boolean hovered = withinContentAreaPoint(mx, my) && my >= y - scroll && my < y - scroll + ROW_HEIGHT;
                int limit = getRight() - x - 6;
                var entry = metadata.get(index);
                String size = entry != null && entry.size() >= 3 ? entry.get(2) : "";
                String heading = entry != null && entry.size() >= 3 && !entry.get(1).isBlank()
                        && !"backup".equals(entry.get(0)) ? entry.get(1) : message.getString();
                int sizeWidth = size.isBlank() ? 0 : Math.min(font.width(size) + 6, limit / 2);
                int titleWidth = limit - sizeWidth;
                String display = shorten(Component.literal(heading), titleWidth);
                if (hovered && !display.equals(message.getString())) hoveredDetail = message;
                text(g, display, x, y, titleWidth, ROW_HEIGHT, 9, false, false, RecoveryPaint.INK);
                if (sizeWidth > 0) text(g, size, x + titleWidth + 3, y, sizeWidth - 3, ROW_HEIGHT,
                        8, false, true, RecoveryPaint.MUTED);
            }
        }

        @Override protected void renderDecorations(GuiGraphics g) {
            if (!scrollbarVisible()) return;
            int x = getRight() + 2;
            int y = getY() + thumbTop();
            if (!paint.pill(g, x, getY(), 4, getHeight(), RecoveryPaint.LINE, RecoveryPaint.LINE, 4))
                g.fill(x, getY(), x + 4, getBottom(), RecoveryPaint.LINE);
            if (!paint.pill(g, x, y, 4, thumbHeight(), RecoveryPaint.MINT, RecoveryPaint.MINT, 4))
                g.fill(x, y, x + 4, y + thumbHeight(), FallbackUi.MINT);
        }

        private int thumbHeight() {
            return Math.min(getHeight() - 1, Math.max(12, getHeight() * getHeight() / getInnerHeight()));
        }

        private int thumbTop() {
            return (int) Math.round(scrollAmount() * (getHeight() - thumbHeight()) / getMaxScrollAmount());
        }

        @Override public boolean isMouseOver(double x, double y) {
            return super.isMouseOver(x, y) || overTrack(x, y);
        }

        private boolean overTrack(double x, double y) {
            return scrollbarVisible() && x >= getRight() && x < getRight() + SCROLLBAR_WIDTH
                    && y >= getY() && y < getBottom();
        }

        @Override public boolean mouseClicked(double x, double y, int button) {
            if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return false;
            grabOffset = -1;
            if (!overTrack(x, y)) return withinContentAreaPoint(x, y);
            double offset = y - getY() - thumbTop();
            if (offset >= 0 && offset < thumbHeight()) {
                grabOffset = offset;
            } else {
                grabOffset = thumbHeight() / 2.0;
                dragThumb(y);
            }
            return true;
        }

        @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
            if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || grabOffset < 0) return false;
            dragThumb(y);
            return true;
        }

        private void dragThumb(double y) {
            setScrollAmount((y - getY() - grabOffset) * getMaxScrollAmount() / (getHeight() - thumbHeight()));
        }

        @Override public boolean mouseReleased(double x, double y, int button) {
            if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT || grabOffset < 0) return false;
            grabOffset = -1;
            return true;
        }

        @Override public boolean keyPressed(int key, int scancode, int modifiers) {
            if (!scrollbarVisible()) return false;
            double amount = switch (key) {
                case GLFW.GLFW_KEY_UP -> scrollAmount() - ROW_HEIGHT;
                case GLFW.GLFW_KEY_DOWN -> scrollAmount() + ROW_HEIGHT;
                case GLFW.GLFW_KEY_PAGE_UP -> scrollAmount() - getHeight() + ROW_HEIGHT;
                case GLFW.GLFW_KEY_PAGE_DOWN -> scrollAmount() + getHeight() - ROW_HEIGHT;
                case GLFW.GLFW_KEY_HOME -> 0;
                case GLFW.GLFW_KEY_END -> getMaxScrollAmount();
                default -> Double.NaN;
            };
            if (Double.isNaN(amount)) return false;
            setScrollAmount(amount);
            return true;
        }
    }
}
