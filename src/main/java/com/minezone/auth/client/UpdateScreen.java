package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Окно обязательного обновления: пока есть недостающие файлы — закрыть его нельзя
 * (ни Esc, ни кнопкой). Показывает, какие моды будут установлены и зачем.
 * Весь текст — стандартные виджеты (чёткая отрисовка), описание переносится
 * по строкам и сворачивается/разворачивается. После скачивания игра перезапускается сама.
 */
public class UpdateScreen extends Screen {
    /** Состояние «развёрнуто/свёрнуто» для каждого файла (переживает пересоздание окна). */
    private static final Map<String, Boolean> EXPANDED = new HashMap<>();
    private static final int MAX_WIDTH = 430;
    private static final int COLLAPSED_LINES = 2;

    private StringWidget status;
    private Button download;
    private int panelTop;
    private int panelBottom;

    public UpdateScreen() {
        super(Component.literal("Minezone — обновление клиента"));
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
        int top = Math.max(20, this.height / 2 - 150);
        panelTop = top - 10;

        addLine(top, "§6§lТребуется обновление клиента");
        top += 18;
        addLine(top, "§7Версия сервера: §f" + ClientUpdates.serverVersion()
                + "§7, у вас: §f" + ClientUpdates.ownVersion());
        top += 16;
        addLine(top, "§7Сейчас будут установлены моды:");
        top += 16;

        for (AuthPayloads.FileEntry e : ClientUpdates.needed()) {
            String title = ClientUpdates.infoTitle(e.name());
            String desc = ClientUpdates.infoDesc(e.name());
            addLine(top, "§f• §e" + title + " §7(" + fmtSize(e.size()) + ")");
            top += 13;

            List<String> all = wrap(desc == null ? "" : desc);
            boolean expanded = EXPANDED.getOrDefault(e.name(), false);
            boolean collapsedView = !expanded && all.size() > COLLAPSED_LINES;
            int shown = collapsedView ? COLLAPSED_LINES : all.size();
            for (int i = 0; i < shown; i++) {
                addLine(top, "§7" + all.get(i));
                top += 11;
            }
            if (collapsedView) {
                addLine(top, "§8• • •");
                top += 11;
            }
            if (all.size() > COLLAPSED_LINES) {
                String label = expanded ? "§7▴ Свернуть" : "§7▾ Развернуть";
                Button t = Button.builder(Component.literal(label), b -> {
                            EXPANDED.put(e.name(), !EXPANDED.getOrDefault(e.name(), false));
                            this.rebuildWidgets();
                        })
                        .bounds(cx - 60, top, 120, 14).build();
                addRenderableWidget(t);
                top += 18;
            } else if (!all.isEmpty()) {
                top += 8;
            }
        }
        top += 2;

        status = new StringWidget(cx - 210, top, 420, 12,
                Component.literal("§7Нажмите «Скачать» — игра обновится и перезапустится сама."), this.font);
        addRenderableWidget(status);
        top += 24;

        download = Button.builder(Component.literal("§aСкачать и перезапустить"),
                        b -> {
                            b.active = false;
                            ClientUpdates.requestAll();
                        })
                .bounds(cx - 122, top, 244, 20).build();
        addRenderableWidget(download);

        Button exit = Button.builder(Component.literal("§7Выйти из игры"), b -> Minecraft.getInstance().stop())
                .bounds(cx - 100, top + 26, 200, 20).build();
        addRenderableWidget(exit);

        panelBottom = top + 54;
    }

    /** Центрированная строка-виджет (StringWidget рисует чётко и сам центрирует). */
    private void addLine(int y, String text) {
        addRenderableWidget(new StringWidget(this.width / 2 - 210, y, 420, 11,
                Component.literal(text), this.font));
    }

    /** Перенос текста по словам под заданную ширину (длинные слова режутся посимвольно). */
    private List<String> wrap(String text) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        for (String word : text.split(" ")) {
            if (out.isEmpty()) {
                out.add(word);
                continue;
            }
            String last = out.get(out.size() - 1);
            String joined = last + " " + word;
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
    public void tick() {
        if (status == null) {
            return;
        }
        if (ClientUpdates.isBatReady() && ClientUpdates.restartTicks >= 0) {
            if (ClientUpdates.restartTicks > 0) {
                ClientUpdates.restartTicks--;
            }
            int sec = ClientUpdates.restartTicks / 20 + 1;
            status.setMessage(Component.literal("§aГотово! Файлы обновлены, игра перезапустится через §e"
                    + sec + "§a сек..."));
            if (ClientUpdates.restartTicks == 0) {
                Minecraft.getInstance().stop();
            }
        } else if (ClientUpdates.isDownloading()) {
            long t = Math.max(1, ClientUpdates.totalBytes);
            int pct = (int) (ClientUpdates.downloadedBytes * 100 / t);
            status.setMessage(Component.literal("§eСкачивание... " + pct + "%"));
            if (download != null) {
                download.active = false;
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(g, mouseX, mouseY, partialTick);
        // Тёмная панель под текстом, как у ванильных экранов: иначе буквы висят на размытом фоне мира и «плывут»
        g.fill(this.width / 2 - 240, panelTop, this.width / 2 + 240, panelBottom, 0xD0101010);
        super.render(g, mouseX, mouseY, partialTick);
    }

    private static String fmtSize(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f МБ", bytes / 1048576.0);
        }
        if (bytes >= 1024) {
            return (bytes / 1024) + " КБ";
        }
        return bytes + " Б";
    }
}

