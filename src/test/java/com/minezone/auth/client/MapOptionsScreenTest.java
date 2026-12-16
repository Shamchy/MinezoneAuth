package com.minezone.auth.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import net.minecraft.client.StringSplitter;
import net.minecraft.network.chat.Style;
import org.junit.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class MapOptionsScreenTest {
    @Test public void noneLabelReflectsWhetherAllMapComponentsAreOffered() {
        assertEquals("minezoneauth.optional_mods.none", MapOptionsScreen.noneKey(catalog(ModChoices.MAP_IDS)));
        for (var offered : List.of(Set.of("journeymap"), Set.of("xaerominimap", "xaeroworldmap"),
                Set.of("journeymap", "xaeroworldmap"), Set.<String>of())) {
            assertEquals("minezoneauth.menu.none_listed", MapOptionsScreen.noneKey(catalog(offered)));
        }
    }

    @Test public void wrappedHelpFitsBetweenOptionsAndActionsInBothLanguagesAndContexts() throws Exception {
        int lineHeight = 9;
        // Use Minecraft's wrapper with generous glyph widths so the test needs no textures or renderer.
        var splitter = new StringSplitter((codePoint, style) -> codePoint == ' ' ? 4 : 8);
        for (String locale : List.of("ru_ru", "en_us")) {
            var translations = translations(locale);
            var backup = text(translations, "minezoneauth.menu.backup");
            var reconnect = text(translations, "minezoneauth.optional_mods.reconnect");
            for (String note : List.of(backup, backup + " " + reconnect)) {
                for (int width : List.of(320, 384, 640)) {
                    int lines = splitter.splitLines(note, MapOptionsScreen.noteWidth(width), Style.EMPTY).size();
                    for (int optionCount : List.of(1, 2, 3)) {
                        var normal = MapOptionsScreen.Layout.centered(240, optionCount, lines, lineHeight, 0);
                        var underWarning = MapOptionsScreen.Layout.centered(240, optionCount, lines, lineHeight, 56);
                        assertFits(normal, optionCount, lines, lineHeight, 1);
                        assertFits(underWarning, optionCount, lines, lineHeight, 60);
                    }
                }
            }
            assertTrue(splitter.stringWidth(text(translations, "minezoneauth.optional_mods.continue")) <= 186);
            assertTrue(splitter.stringWidth("✓ " + text(translations, "minezoneauth.menu.none_listed")) <= 256);
            assertTrue(splitter.stringWidth("✓ " + text(translations, "minezoneauth.optional_mods.none")) <= 256);
        }
    }

    @Test public void warningFirstShiftsTheOriginalLayoutAndOnlyCompactsWhenNeeded() {
        assertEquals(new MapOptionsScreen.Layout(45, 63, 117, 174),
                MapOptionsScreen.Layout.centered(240, 2, 5, 9, 0));
        assertEquals(new MapOptionsScreen.Layout(60, 78, 132, 189),
                MapOptionsScreen.Layout.centered(240, 2, 5, 9, 56));
        assertEquals(new MapOptionsScreen.Layout(60, 78, 156, 213),
                MapOptionsScreen.Layout.centered(240, 3, 5, 9, 56));
        assertEquals(new MapOptionsScreen.Layout(60, 74, 147, 206),
                MapOptionsScreen.Layout.centered(240, 3, 6, 9, 56));
        assertEquals(MapOptionsScreen.Layout.centered(320, 3, 5, 9, 0),
                MapOptionsScreen.Layout.centered(320, 3, 5, 9, 56));
    }

    private static void assertFits(MapOptionsScreen.Layout layout, int options, int lines, int lineHeight, int top) {
        assertTrue(layout.titleY() >= top);
        assertTrue(layout.titleY() + lineHeight < layout.optionsY());
        assertTrue(layout.optionsY() + 24 * (options - 1) + 20 < layout.noteY());
        assertTrue(layout.noteY() + lines * lineHeight < layout.footerY());
        assertTrue(layout.footerY() + 20 <= 236);
    }

    private static JsonObject translations(String locale) throws Exception {
        String path = "/assets/minezoneauth/lang/" + locale + ".json";
        try (var input = Objects.requireNonNull(MapOptionsScreenTest.class.getResourceAsStream(path));
                var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static String text(JsonObject translations, String key) {
        return translations.get(key).getAsString();
    }

    private static OptionalMods catalog(Set<String> ids) {
        return new OptionalMods(ids.stream().map(id -> new OptionalMods.Item(id, id,
                new Pack.Entry(id + ".jar", 1, "0".repeat(64)), List.of())).toList());
    }
}
