package com.minezone.auth.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Экран «Сервер переехал»: показывает новый адрес и инструкцию,
 * кнопка «Скопировать адрес» кладёт адрес в буфер обмена,
 * «К списку серверов» — отключает от старого сервера.
 */
public class MigrationScreen extends Screen {
    private static final int MAX_WIDTH = 430;

    private final String address;
    private final String message;
    private StringWidget status;
    private int panelTop;
    private int panelBottom;

    public MigrationScreen(String address, String message) {
        super(Component.literal("Minezone — переезд сервера"));
        this.address = address == null ? "" : address;
        this.message = message == null ? "" : message;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return true;
    }

    @Override
    protected void init() {
        int cx = this.width / 2;
        int top = Math.max(20, this.height / 2 - 90);
        panelTop = top - 10;

        addLine(top, "§c§lСервер переехал на новый адрес!");
        top += 18;
        if (!address.isEmpty()) {
            addLine(top, "§fНовый адрес: §a" + address);
            top += 14;
        }
        top += 4;
        for (String line : wrapAll(message)) {
            addLine(top, line);
            top += 11;
        }
        top += 10;

        status = new StringWidget(cx - 210, top, 420, 12,
                Component.literal("§7Нажмите «Скопировать адрес» — и замените адрес в списке серверов."), this.font);
        addRenderableWidget(status);
        top += 24;

        Button copy = Button.builder(Component.literal("§a📋 Скопировать адрес"), b -> {
                    Minecraft.getInstance().keyboardHandler.setClipboard(address);
                    status.setMessage(Component.literal("§aАдрес скопирован в буфер обмена!"));
                })
                .bounds(cx - 110, top, 220, 20).build();
        addRenderableWidget(copy);

        Button back = Button.builder(Component.literal("§7К списку серверов"), b -> {
                    Minecraft mc = Minecraft.getInstance();
                    if (mc.getConnection() != null) {
                        mc.getConnection().getConnection().disconnect(Component.literal("Выход в список серверов"));
                    }
                })
                .bounds(cx - 100, top + 26, 200, 20).build();
        addRenderableWidget(back);

        panelBottom = top + 54;
    }

    /** Центрированная строка-виджет. */
    private void addLine(int y, String text) {
        addRenderableWidget(new StringWidget(this.width / 2 - 210, y, 420, 11,
                Component.literal(text), this.font));
    }

    /** Сообщение на строки: по \\n и по ширине окна. */
    private List<String> wrapAll(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        for (String para : text.split("\\n")) {
            out.addAll(wrap(para));
        }
        return out;
    }

    private List<String> wrap(String text) {
        List<String> out = new ArrayList<>();
        for (String word : text.split(" ")) {
            if (out.isEmpty()) {
                out.add(word);
                continue;
            }
            String joined = out.get(out.size() - 1) + " " + word;
            if (this.font.width(joined) <= MAX_WIDTH) {
                out.set(out.size() - 1, joined);
            } else {
                out.add(word);
            }
        }
        List<String> fixed = new ArrayList<>();
        for (String line : out) {
            while (this.font.width(line) > MAX_WIDTH && line.length() > 1) {
                int cut = line.length();
                while (cut > 1 && this.font.width(line.substring(0, cut)) > MAX_WIDTH) {
                    cut--;
                }
                fixed.add(line.substring(0, cut));
                line = line.substring(cut);
            }
            fixed.add(line);
        }
        return fixed;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g, mouseX, mouseY, partialTick);
        g.fill(this.width / 2 - 240, panelTop, this.width / 2 + 240, panelBottom, 0xD0101010);
        super.render(g, mouseX, mouseY, partialTick);
    }
}
