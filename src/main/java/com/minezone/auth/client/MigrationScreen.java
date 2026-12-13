package com.minezone.auth.client;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/** Vanilla migration notice for clients without the account views in UI Kit. */
final class MigrationScreen extends Screen {
    private final String address;
    private final String message;
    private final Runnable copy;
    private final Runnable leave;
    private List<FormattedCharSequence> lines = List.of();
    private int top;
    private int messageTop;
    private int visibleLines;
    private int firstLine;
    private int statusTop;
    private boolean copied;

    MigrationScreen(String address, String message, Runnable copy, Runnable leave) {
        super(Component.literal("Minezone — переезд сервера"));
        this.address = address;
        this.message = message;
        this.copy = copy;
        this.leave = leave;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    protected void init() {
        int contentWidth = Math.max(1, Math.min(336, width - 40));
        lines = message.isEmpty() ? List.of() : font.split(Component.literal(message), contentWidth);
        int header = address.isEmpty() ? 23 : 48;
        int fixedHeight = header + 54;
        visibleLines = Math.clamp((height - fixedHeight - 24) / 11, 0, lines.size());
        firstLine = Math.min(firstLine, lines.size() - visibleLines);
        top = Math.max(12, (height - fixedHeight - visibleLines * 11) / 2);
        messageTop = top + header;
        statusTop = messageTop + visibleLines * 11 + 6;
        int w = Math.min(160, (contentWidth - 8) / 2);
        addRenderableWidget(FallbackUi.button(font, Component.literal("Скопировать адрес"),
                width / 2 - w - 4, statusTop + 16, w, true, () -> {
            copy.run();
            copied = true;
        })).active = !address.isEmpty();
        addRenderableWidget(FallbackUi.button(font, Component.literal("К списку серверов"),
                width / 2 + 4, statusTop + 16, w, false, leave));
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (lines.size() > visibleLines && vertical != 0 && y >= messageTop && y < statusTop) {
            firstLine = Math.clamp(firstLine + (vertical > 0 ? -1 : 1), 0, lines.size() - visibleLines);
            return true;
        }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
        int halfWidth = Math.min(168, (width - 40) / 2);
        FallbackUi.window(graphics, font, width, height, top - 10, halfWidth * 2 + 24, statusTop + 56 - top,
                "Новый адрес сервера", copied ? FallbackUi.MINT : FallbackUi.WARNING);
        if (!address.isEmpty()) {
            FallbackUi.recess(graphics, width / 2 - halfWidth, top + 18, 2 * halfWidth, 20, false);
            String label = font.plainSubstrByWidth(address, halfWidth * 2 - 12);
            if (!label.equals(address) && mouseY >= top + 18 && mouseY < top + 38)
                setTooltipForNextRenderPass(Component.literal(address));
            graphics.drawCenteredString(font, label, width / 2, top + 24, FallbackUi.MINT);
        }
        for (int i = 0; i < visibleLines; i++) {
            var line = lines.get(firstLine + i);
            graphics.drawString(font, line, (width - font.width(line)) / 2,
                    messageTop + i * 11, 0xFFFFFFFF);
        }
        String status = copied ? "Адрес скопирован в буфер обмена." : "Замените адрес в списке серверов.";
        graphics.drawCenteredString(font, status, width / 2, statusTop, copied ? FallbackUi.MINT : 0xFFB4C7DC);
    }
}
