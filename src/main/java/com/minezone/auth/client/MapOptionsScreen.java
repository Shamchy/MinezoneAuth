package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Partial server catalog or an older UI Kit. Never present an unavailable map. */
final class MapOptionsScreen extends Screen {
    private static final int BUTTON_HEIGHT = 20;
    private static final int ROW_GAP = 4;
    private static final int TITLE_GAP = 9;
    private static final int NOTE_GAP = 10;
    private static final int FOOTER_GAP = 12;
    private static final int WARNING_GAP = 4;
    private static final int COMPACT_GROUP_GAP = 5;
    private final ModChoices choices;
    private final boolean playing, dual;
    private final Consumer<Set<String>> save;
    private final Runnable cancel;
    private Set<String> selected;
    private final java.util.List<Runnable> refresh = new java.util.ArrayList<>();
    private List<FormattedCharSequence> noteLines = List.of();
    private Layout layout;

    MapOptionsScreen(ModChoices choices, boolean playing, boolean dual, Consumer<Set<String>> save, Runnable cancel) {
        super(Component.translatable("minezoneauth.menu.maps"));
        this.choices = choices;
        this.playing = playing;
        this.dual = dual;
        this.save = save;
        this.cancel = cancel;
        if (ModChoices.validMaps(choices.catalog(), choices.maps())) selected = choices.maps();
    }

    @Override protected void init() {
        refresh.clear();
        var catalog = choices.catalog();
        boolean journey = catalog.resolve(Set.of("journeymap")).contains("journeymap");
        var xaero = ModChoices.xaero(catalog);
        int optionCount = 1 + (journey ? 1 : 0) + (xaero.isEmpty() ? 0 : 1);
        var note = Component.translatable(dual ? "minezoneauth.menu.instant" : "minezoneauth.menu.backup");
        if (playing && !dual) note.append(" ").append(Component.translatable("minezoneauth.optional_mods.reconnect"));
        int noteWidth = noteWidth(width);
        noteLines = font.split(note, noteWidth);
        // Snapshot queued and visible warnings so hit targets stay put as the toast exits.
        var warning = minecraft.getToasts().getToast(SystemToast.class, SystemToast.SystemToastId.UNSECURE_SERVER_WARNING);
        int warningBottom = warning != null && width - warning.width() < (width + noteWidth + 1) / 2
                ? warning.height() : 0;
        layout = Layout.centered(height, optionCount, noteLines.size(), font.lineHeight, warningBottom);

        int y = layout.optionsY();
        if (journey)
            y = option(y, Component.literal("JourneyMap"), Set.of("journeymap"));
        if (!xaero.isEmpty()) {
            String name = xaero.size() == 2 ? "Xaero (Minimap + World Map)"
                    : xaero.contains("xaerominimap") ? "Xaero’s Minimap" : "Xaero’s World Map";
            y = option(y, Component.literal(name), xaero);
        }
        option(y, Component.translatable(noneKey(catalog)), Set.of());
        var apply = addRenderableWidget(Button.builder(Component.translatable("minezoneauth.optional_mods."
                + (playing ? "save" : "continue")), b -> save.accept(selected))
                .bounds(width / 2 - 148, layout.footerY(), 190, BUTTON_HEIGHT).build());
        refresh.add(() -> apply.active = selected != null);
        refresh.forEach(Runnable::run);
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose())
                .bounds(width / 2 + 48, layout.footerY(), 100, BUTTON_HEIGHT).build());
    }

    static String noneKey(OptionalMods catalog) {
        return catalog.resolve(ModChoices.MAP_IDS).containsAll(ModChoices.MAP_IDS)
                ? "minezoneauth.optional_mods.none" : "minezoneauth.menu.none_listed";
    }

    static int noteWidth(int width) {
        return Math.min(width - 16, 360);
    }

    record Layout(int titleY, int optionsY, int noteY, int footerY) {
        static Layout centered(int height, int options, int noteLines, int lineHeight, int warningBottom) {
            int optionHeight = options * BUTTON_HEIGHT + (options - 1) * ROW_GAP;
            int noteHeight = noteLines * lineHeight;
            int contentHeight = lineHeight + optionHeight + noteHeight + BUTTON_HEIGHT;
            int totalHeight = contentHeight + TITLE_GAP + NOTE_GAP + FOOTER_GAP;
            int minTop = warningBottom == 0 ? 0 : warningBottom + WARNING_GAP;
            boolean compact = warningBottom > 0 && minTop + totalHeight + WARNING_GAP > height;
            int optionsOffset = lineHeight + (compact ? COMPACT_GROUP_GAP : TITLE_GAP);
            int noteOffset = optionsOffset + optionHeight + (compact ? COMPACT_GROUP_GAP : NOTE_GAP);
            int footerOffset = noteOffset + noteHeight + (compact ? COMPACT_GROUP_GAP : FOOTER_GAP);
            int top = (height - footerOffset - BUTTON_HEIGHT) / 2;
            if (warningBottom > 0) top = Math.max(minTop, top);
            return new Layout(top, top + optionsOffset, top + noteOffset, top + footerOffset);
        }
    }

    private int option(int y, Component text, Set<String> ids) {
        boolean allowed = ModChoices.validMaps(choices.catalog(), choices.catalog().resolve(ids));
        var button = addRenderableWidget(Button.builder(text, b -> {
            selected = ids;
            refresh.forEach(Runnable::run);
        }).bounds(width / 2 - 130, y, 260, BUTTON_HEIGHT).build());
        refresh.add(() -> button.setMessage(ids.equals(selected) ? Component.literal("✓ ").append(text) : text));
        button.active = allowed;
        return y + BUTTON_HEIGHT + ROW_GAP;
    }

    @Override public void onClose() { cancel.run(); }

    @Override public void render(GuiGraphics g, int x, int y, float delta) {
        super.render(g, x, y, delta);
        g.drawCenteredString(font, title, width / 2, layout.titleY(), 0x62ECCA);
        int lineY = layout.noteY();
        for (var line : noteLines) {
            g.drawCenteredString(font, line, width / 2, lineY, 0xD5EDFF);
            lineY += font.lineHeight;
        }
    }
}
