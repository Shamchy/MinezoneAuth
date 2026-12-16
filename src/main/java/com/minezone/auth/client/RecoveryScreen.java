package com.minezone.auth.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Vanilla-only recovery UI. The updater must stay usable while the kit itself installs. */
final class RecoveryScreen extends Screen {
    private static final int PAGE_SIZE = 4;
    private final UpdateViews.Model model;
    private final int fileStart;
    private final String fingerprint;
    private int page, top, left, contentWidth, panelHeight;
    private boolean copied;

    RecoveryScreen(UpdateViews.Model model) {
        super(model.title());
        this.model = model;
        var rows = model.details();
        String pin = rows.size() == 4 ? rows.get(2).getString() + rows.get(3).getString() : "";
        fingerprint = pin.matches("[0-9a-fA-F]{64}") ? pin : "";
        fileStart = !rows.isEmpty() && (model.locked() || rows.getFirst().getString().matches("(Старые версии|Замена файлов).*")) ? 1 : 0;
    }

    private int count() { return model.details().size() - fileStart; }

    @Override public void tick() { model.onTick().run(); }
    @Override public boolean shouldCloseOnEsc() { return !model.locked(); }
    @Override public void onClose() {
        if (!model.locked() && model.secondary() != null) model.secondary().run();
    }

    private Button button(Component text, int x, int y, int w, Runnable press) {
        return addRenderableWidget(FallbackUi.button(font, text, x, top + y, w, false, press));
    }

    @Override protected void init() {
        int x = width / 2;
        contentWidth = Math.min(352, width - 40);
        left = (width - contentWidth) / 2;
        panelHeight = model.locked() && model.secondary() == null ? 96 : 224;
        top = (height - panelHeight) / 2;
        boolean trust = !fingerprint.isEmpty();
        if (trust) {
            button(Component.literal("Скопировать SHA-256"), x - 112, 128, 224, () -> {
                minecraft.keyboardHandler.setClipboard(fingerprint);
                copied = true;
            });
        } else if (count() > PAGE_SIZE) {
            button(Component.literal("<"), x - 84, 134, 24, () -> {
                page--;
                rebuildWidgets();
            }).active = page > 0;
            button(Component.literal(">"), x + 60, 134, 24, () -> {
                page++;
                rebuildWidgets();
            }).active = (page + 1) * PAGE_SIZE < count();
        }
        if (model.primary() != null) {
            addRenderableWidget(FallbackUi.button(font, model.labels().getFirst(), x - 112, top + 166, 224, !trust, model.primary()));
        }
        if (model.secondary() != null) {
            Button back = addRenderableWidget(FallbackUi.button(font,
                    trust ? Component.literal("Не доверять и выйти") : model.labels().getLast(),
                    x - 112, top + 192, 224, trust || model.primary() == null, model.secondary()));
            if (trust) setInitialFocus(back);
        }
    }

    @Override public void renderBackground(GuiGraphics g, int mx, int my, float delta) {
        int x = width / 2;
        boolean trust = !fingerprint.isEmpty();
        boolean restart = model.locked() && model.secondary() != null;
        boolean failed = !model.locked() && model.primary() == null;
        FallbackUi.window(g, font, width, height, top, contentWidth + 24, panelHeight,
                trust ? "Проверка сертификата" : restart ? "Установка обновлений" : title.getString(),
                failed ? FallbackUi.ERROR : trust || restart ? FallbackUi.WARNING : FallbackUi.MINT);
        if (trust) {
            row(g, 0, 35, mx, my);
            row(g, 1, 51, mx, my);
            FallbackUi.recess(g, left, top + 65, contentWidth, 35, false);
            for (int i = 0; i < 2; i++) {
                String hash = fingerprint.substring(i * 32, i * 32 + 32).replaceAll("(.{8})(?!$)", "$1  ");
                g.drawCenteredString(font, hash, x, top + 72 + 13 * i, 0xFFFFFF);
            }
            g.drawCenteredString(font, copied ? "Отпечаток скопирован" : "Если данные различаются, выйдите",
                    x, top + 109, copied ? FallbackUi.MINT : FallbackUi.WARNING);
            return;
        }
        var lines = font.split(model.status().get(), contentWidth);
        int maxLines = failed ? 11 : 2;
        for (int i = 0; i < Math.min(maxLines, lines.size()); i++) {
            var line = lines.get(i);
            g.drawString(font, line, x - font.width(line) / 2, top + 34 + i * 11,
                    failed ? 0xFFFFA29C : restart ? 0xFFFFCF84 : 0xFFFFFFFF, false);
        }
        double progress = model.progress().getAsDouble();
        if (progress >= 0) {
            int end = left + (int) Math.round(contentWidth * Math.clamp(progress, 0, 1));
            FallbackUi.recess(g, left - 2, top + 63, contentWidth + 4, 10, false);
            g.fillGradient(left, top + 65, end, top + 71, 0xFFAAFFE4, FallbackUi.MINT);
        }
        if (restart) g.drawCenteredString(font, "При выходе запустите игру из лаунчера", x, top + 57, 0xFFFFFF);
        if (fileStart > 0) row(g, 0, 69, mx, my);
        int start = page * PAGE_SIZE, end = Math.min(start + PAGE_SIZE, count());
        for (int i = start; i < end; i++) row(g, fileStart + i, 82 + 12 * (i - start), mx, my);
        if (count() > PAGE_SIZE) {
            String range = start + 1 == end ? Integer.toString(end) : (start + 1) + "–" + end;
            g.drawCenteredString(font, range + " из " + count(), x, top + 140, 0xD5EDFF);
        }
    }

    private void row(GuiGraphics g, int index, int y, int mx, int my) {
        var line = model.details().get(index);
        String display = line.getString();
        if (font.width(line) > contentWidth) {
            display = font.plainSubstrByWidth(display, contentWidth - font.width("…")) + "…";
            if (mx >= left && mx < left + contentWidth && my >= top + y && my < top + y + 11)
                setTooltipForNextRenderPass(line);
        }
        g.drawCenteredString(font, display, width / 2, top + y, 0xD5EDFF);
    }
}
