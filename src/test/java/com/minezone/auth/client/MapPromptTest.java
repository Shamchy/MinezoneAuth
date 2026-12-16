package com.minezone.auth.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class MapPromptTest {
    private static final OptionalMods FULL_CATALOG = catalog(ModChoices.MAP_IDS);
    private static final OptionalMods PARTIAL_CATALOG = catalog(Set.of("journeymap", "xaerominimap"));

    @Test public void promptReflectionUsesTheExactContractIndependentlyOfTheMapPicker() throws Exception {
        var empty = new ModChoices(new OptionalMods(List.of()), Set.of(), false);
        assertTrue(MapChoiceViews.create(empty, false, ids -> {}, () -> {}) instanceof MapOptionsScreen);
        assertNull(MapChoiceViews.lookupPrompt("ru.minezone.uikit.client.MapChoiceScreen"));
        assertNull(MapChoiceViews.lookupPrompt(Screen.class.getName()));
        var factory = MapChoiceViews.lookupPrompt(PromptFixture.class.getName());
        assertNotNull(factory);
        var prompt = MapChoiceViews.saveFailedPrompt();
        var answers = new ArrayList<Boolean>();
        var themed = (PromptFixture) prompt.instantiate(factory, answers::add);
        assertEquals(prompt, themed.prompt);
        themed.decision.accept(true);
        themed.decision.accept(false);
        assertEquals(List.of(true, false), answers);

        var saving = MapChoiceViews.savingPrompt();
        var themedSaving = (PromptFixture) saving.instantiate(factory, ignored -> {});
        assertEquals(List.of(), themedSaving.prompt.actions());
        assertEquals(Component.empty(), themedSaving.prompt.subtitle());
        assertEquals(Component.empty(), themedSaving.prompt.detail());
        assertEquals(Component.empty(), themedSaving.prompt.note());
    }

    @Test public void leavingJourneyWithJmiGoesStraightToTheRelevantAction() {
        var xaero = Set.of("xaerominimap", "xaeroworldmap");
        var installed = Set.of("journeymap", "jmi");
        for (var catalog : List.of(FULL_CATALOG, PARTIAL_CATALOG)) {
            var current = new ModChoices(catalog, installed, false);
            assertEquals(ChoiceMenu.Step.DOWNLOAD, ChoiceMenu.nextStep(current,
                    ModChoices.xaero(catalog), installed::contains, id -> !installed.contains(id)));
            assertEquals(ChoiceMenu.Step.RESTART, ChoiceMenu.nextStep(current,
                    Set.of(), installed::contains, id -> false));
        }
        var current = new ModChoices(FULL_CATALOG, installed, false);
        assertEquals(ChoiceMenu.Step.SAVE, ChoiceMenu.nextStep(current, xaero, id -> true, id -> false));
        assertEquals(ChoiceMenu.Step.RESTART, ChoiceMenu.nextStep(current, Set.of(), id -> true, id -> false));
    }

    @Test public void localizedPromptsFitBelowBothToastOrders() throws Exception {
        // Stress text wrapping separately from the typical advances of the button labels.
        var splitter = new StringSplitter((codePoint, style) -> codePoint == ' ' ? 4 : 8);
        var buttonFont = new StringSplitter((codePoint, style) -> codePoint == ' ' ? 4 : 7);
        for (String locale : List.of("ru_ru", "en_us")) {
            var translations = translations(locale);
            for (var prompt : List.of(MapChoiceViews.savingPrompt(), MapChoiceViews.saveFailedPrompt())) {
                for (int width : List.of(320, 384)) {
                    int textWidth = FallbackMapPromptScreen.contentWidth(width);
                    int header = lines(splitter, prompt.title(), translations, textWidth)
                            + lines(splitter, prompt.subtitle(), translations, textWidth);
                    int heading = lines(splitter, prompt.heading(), translations, textWidth);
                    int detail = lines(splitter, prompt.detail(), translations, textWidth);
                    int note = lines(splitter, prompt.note(), translations, textWidth);
                    boolean actions = !prompt.actions().isEmpty();
                    var layout = FallbackMapPromptScreen.Layout.fitted(240, header, heading, detail, note, 9, actions);
                    for (int toastBottom : List.of(88, 96)) {
                        assertTrue(locale, layout.panelTop() >= toastBottom + 4);
                    }
                    assertTrue(locale, layout.titleY() + header * 9 < layout.headingY());
                    assertEquals(locale, detail * 9, layout.messageHeight());
                    assertTrue(locale, layout.messageY() + detail * 9 <= layout.buttonsY());
                    if (actions) assertTrue(locale, layout.buttonsY() + 20 <= layout.noteY());
                    assertTrue(locale, layout.noteY() + note * 9 < layout.panelBottom());
                    assertTrue(locale, layout.panelBottom() <= 236);
                    for (var action : prompt.actions()) {
                        String caption = translated(action, translations);
                        assertTrue(caption, buttonFont.stringWidth(caption) <= (textWidth - 8) / 2 - 16);
                    }
                }
            }
        }
    }

    @Test public void longDetailLeavesSpaceForTheQuestionBothActionsAndTheNote() {
        var fits = FallbackMapPromptScreen.Layout.fitted(240, 2, 1, 3, 1, 9, true);
        var wraps = FallbackMapPromptScreen.Layout.fitted(240, 2, 1, 4, 1, 9, true);
        var overflows = FallbackMapPromptScreen.Layout.fitted(240, 2, 1, 30, 1, 9, true);
        assertEquals(27, fits.messageHeight());
        assertEquals(32, wraps.messageHeight());
        assertEquals(wraps, overflows);
        assertEquals(236, overflows.panelBottom());
    }

    @Test public void fallbackStartsOnReturnAndKeepsTheExistingActionOrder() {
        var answers = new ArrayList<Boolean>();
        var prompt = MapChoiceViews.saveFailedPrompt();
        var screen = new FallbackMapPromptScreen(prompt, answers::add);
        screen.addActions(20, 190, 140);
        var yes = (Button) screen.children().getFirst();
        var no = (Button) screen.children().getLast();
        assertEquals(prompt.actions(), List.of(yes.getMessage(), no.getMessage()));
        assertTrue(yes.getX() < no.getX());

        screen.setInitialFocus();
        assertSame(no, screen.getFocused());
        assertTrue(no.isFocused());
        assertTrue(answers.isEmpty());

        var previous = screen.nextFocusPath(new FocusNavigationEvent.TabNavigation(false));
        screen.clearFocus();
        assertNotNull(previous);
        previous.applyFocus(true);
        assertSame(yes, screen.getFocused());
        screen.setInitialFocus();
        assertSame(no, screen.getFocused());

        no.onPress();
        yes.onPress();
        screen.onClose();
        assertEquals(List.of(false), answers);

        var fresh = new FallbackMapPromptScreen(prompt, answers::add);
        fresh.addActions(20, 190, 140);
        ((Button) fresh.children().getFirst()).onPress();
        fresh.onClose();
        assertEquals(List.of(false, true), answers);
    }

    @Test public void escapeClosesFailureButCannotDismissPendingSave() {
        var answers = new ArrayList<Boolean>();
        var failed = new FallbackMapPromptScreen(MapChoiceViews.saveFailedPrompt(), answers::add);
        assertTrue(failed.keyPressed(256, 0, 0));
        var saving = MapChoiceViews.prompt(MapChoiceViews.savingPrompt(), answers::add);
        assertTrue(saving instanceof FallbackMapPromptScreen);
        assertTrue(saving.children().isEmpty());
        assertFalse(saving.keyPressed(256, 0, 0));
        saving.onClose();
        assertEquals(List.of(false), answers);
    }

    @Test public void restartPromptKeepsAllThreeLabelsAndFitsBelowToasts() throws Exception {
        var font = new StringSplitter((codePoint, style) -> codePoint == ' ' ? 4 : 7);
        for (String locale : List.of("ru_ru", "en_us")) {
            var translations = translations(locale);
            for (boolean missing : List.of(false, true)) {
                var prompt = MapChoiceViews.restartPromptContent(missing);
                assertEquals(3, prompt.actions().size());
                for (int width : List.of(320, 384)) {
                    int content = FallbackMapPromptScreen.contentWidth(width);
                    float primary = font.stringWidth(translated(prompt.actions().getFirst(), translations));
                    float later = font.stringWidth(translated(prompt.actions().get(1), translations));
                    float cancel = font.stringWidth(translated(prompt.actions().getLast(), translations));
                    assertTrue(primary + 16 <= content);
                    assertTrue(Math.max((content - 8) / 2, later + 16) + 8 + cancel + 12 <= content);
                    int detail = lines(font, prompt.detail(), translations, content);
                    var layout = FallbackMapPromptScreen.Layout.fitted(240, 1,
                            lines(font, prompt.heading(), translations, content), detail,
                            lines(font, prompt.note(), translations, content), 9, 2);
                    assertTrue(layout.panelTop() >= 100);
                    assertEquals(detail * 9, layout.messageHeight());
                    assertTrue(layout.buttonsY() + 48 <= layout.panelBottom());
                    assertTrue(layout.panelBottom() <= 236);
                }
            }
        }
    }

    @Test public void threeActionsKeepSafeFocusAndSelectExactlyOnce() {
        var actions = MapChoiceViews.RestartAction.values();
        for (var expected : actions) {
            var answers = new ArrayList<MapChoiceViews.RestartAction>();
            var screen = (FallbackMapPromptScreen) MapChoiceViews.restartPrompt(false, answers::add);
            screen.addRestartActions(20, 145, 280, 180);
            screen.setInitialFocus();
            assertSame(screen.children().getLast(), screen.getFocused());
            if (expected == MapChoiceViews.RestartAction.CANCEL) {
                assertTrue(screen.keyPressed(256, 0, 0));
            } else {
                ((Button) screen.children().get(expected.ordinal())).onPress();
            }
            ((Button) screen.children().getFirst()).onPress();
            screen.onClose();
            assertEquals(List.of(expected), answers);
        }
    }

    private static OptionalMods catalog(Set<String> ids) {
        return new OptionalMods(ids.stream().map(id -> new OptionalMods.Item(id, id,
                new Pack.Entry(id + ".jar", 1, "0".repeat(64)), List.of())).toList());
    }

    private static JsonObject translations(String locale) throws Exception {
        String path = "/assets/minezoneauth/lang/" + locale + ".json";
        try (var input = Objects.requireNonNull(MapPromptTest.class.getResourceAsStream(path));
                var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            var translations = JsonParser.parseReader(reader).getAsJsonObject();
            translations.addProperty("gui.cancel", locale.equals("ru_ru") ? "Отмена" : "Cancel");
            return translations;
        }
    }

    private static int lines(StringSplitter splitter, Component text, JsonObject translations, int width) {
        String translated = translated(text, translations);
        return translated.isEmpty() ? 0 : splitter.splitLines(translated, width, Style.EMPTY).size();
    }

    private static String translated(Component text, JsonObject translations) {
        if (text.getContents() instanceof TranslatableContents translatable) {
            return translations.get(translatable.getKey()).getAsString();
        }
        return text.getString();
    }

    @Test public void restartPromptUsesItsOwnThreeActionContract() throws Exception {
        assertNull(MapChoiceViews.lookupRestart(PromptFixture.class.getName()));
        assertNull(MapChoiceViews.lookupPrompt(RestartFixture.class.getName()));
        var factory = MapChoiceViews.lookupRestart(RestartFixture.class.getName());
        assertNotNull(factory);
        var prompt = MapChoiceViews.restartPromptContent(true);
        var answers = new ArrayList<Integer>();
        var screen = (RestartFixture) prompt.instantiateRestart(factory, answers::add);
        assertEquals(prompt, screen.prompt);
        for (int i = 0; i < 3; i++) screen.decision.accept(i);
        assertEquals(List.of(0, 1, 2), answers);
    }

    public static final class RestartFixture extends Screen {
        private final MapChoiceViews.Prompt prompt;
        private final IntConsumer decision;

        public RestartFixture(Component title, Component subtitle, Component heading, Component detail,
                              Component note, List<Component> actions, IntConsumer decision) {
            super(title);
            this.prompt = new MapChoiceViews.Prompt(title, subtitle, heading, detail, note, actions);
            this.decision = decision;
        }
    }

    public static final class PromptFixture extends Screen {
        private final MapChoiceViews.Prompt prompt;
        private final Consumer<Boolean> decision;

        public PromptFixture(Component title, Component subtitle, Component heading, Component detail,
                             Component note, List<Component> actions, Consumer<Boolean> decision) {
            super(title);
            this.prompt = new MapChoiceViews.Prompt(title, subtitle, heading, detail, note, actions);
            this.decision = decision;
        }
    }
}
