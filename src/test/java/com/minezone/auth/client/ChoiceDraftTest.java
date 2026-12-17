package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.*;

public class ChoiceDraftTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();
    private final MapChoicePreferences prefs = new MapChoicePreferences();
    private final OptionalMods catalog = new OptionalMods(List.of(
            item("controlling", "Controlling.jar", "searchables"),
            item("searchables", "Searchables-neoforge-1.21.1-1.0.2.jar"),
            item("moreoverlays", "overlays.jar")));

    @Test public void emptyNextSavesOnceAndDoesNotPromptOnMandatoryUpdates() throws Exception {
        var file = root.getRoot().toPath().resolve("first.properties");
        var initial = prefs.read(file, catalog, id -> false).choices();
        assertTrue(initial.extrasPrompt());
        assertTrue(initial.selected().isEmpty());
        var draft = new ChoiceDraft(file, initial, initial.combine(Set.of(), Set.of()), List.of());
        assertTrue(draft.preview(id -> false).disabled().isEmpty());
        assertFalse(Files.exists(file));
        assertTrue(draft.commit(prefs, Set.of(), Set.of(), id -> false));
        var later = prefs.read(file, catalog, id -> false).choices();
        assertFalse(later.prompt());
        assertFalse(ExtraSelection.needsReview(later, List.of(entry("mandatory.jar"))));
        assertEquals(List.of(entry("mandatory.jar")), later.managed(List.of(entry("mandatory.jar"))));
        assertFalse(draft.matches(file, later, List.of()));
    }

    @Test public void backAndCancelKeepOriginalProfileAndImplicitDependency() throws Exception {
        var file = root.getRoot().toPath().resolve("profile.properties");
        var installed = Set.of("moreoverlays");
        var current = prefs.read(file, catalog, installed::contains).choices();
        assertEquals(installed, current.selected());
        var choice = current.combine(Set.of(), Set.of("controlling"));
        var draft = new ChoiceDraft(file, current, choice, List.of());
        assertEquals(installed, draft.preview(installed::contains).disabled());
        var back = new ExtraSelection(choice, List.of(), Set.of(), current.extraIds());
        assertFalse(back.showOption("searchables"));
        assertTrue(back.locked("searchables"));
        back.toggle("controlling");
        assertTrue(back.selected().isEmpty());
        assertFalse(Files.exists(file));
        assertEquals(current, prefs.read(file, catalog, installed::contains).choices());
        assertFalse(draft.matches(file.resolveSibling("another-pin.properties"), current, List.of()));
        assertFalse(draft.matches(file, current, List.of(entry("other.jar"))));
        assertFalse(draft.matches(file, new ModChoices(new OptionalMods(List.of()), Set.of(), false), List.of()));
        assertFalse(draft.commit(prefs, Set.of(), Set.of(), installed::contains));
        assertFalse(Files.exists(file));
        assertTrue(draft.commit(prefs, installed, Set.of(), installed::contains));
        var saved = prefs.read(file, catalog, installed::contains);
        assertEquals(draft.preview(installed::contains).disabled(), saved.disabled());
        assertEquals(Set.of("controlling", "searchables"), saved.choices().selected());
        assertFalse(saved.choices().prompt());
    }

    @Test public void noMapPreviewCannotAuthorizeMovingAnAddon() throws Exception {
        var file = root.getRoot().toPath().resolve("maps.properties");
        var maps = new OptionalMods(List.of(item("journeymap", "map.jar"),
                item("addon", "extra.jar", "journeymap")));
        var original = prefs.read(file, maps, id -> true).choices();
        var noMap = original.combine(Set.of(), original.extraIds());
        assertTrue(original.mapPrompt());
        assertEquals("addon", ChoiceMenu.mapConflict(original, noMap, id -> true));
        var draft = new ChoiceDraft(file, original, noMap, List.of());
        assertTrue(draft.preview(id -> true).disabled().isEmpty());
        assertEquals(Set.of("journeymap"), draft.preview(id -> true).removals());
        assertFalse(Files.exists(file));
    }

    @Test public void replacementOfSavedBackupIntentInvalidatesPreview() throws Exception {
        var file = root.getRoot().toPath().resolve("saved.properties");
        var choice = new ModChoices(catalog, Set.of(), false);
        choice.save(file, Set.of("moreoverlays"));
        var draft = new ChoiceDraft(file, choice, choice, List.of());
        var plan = draft.preview(id -> true);
        assertEquals(Set.of("moreoverlays"), plan.disabled());
        choice.save(file, Set.of());
        assertFalse(draft.commit(prefs, plan.disabled(), plan.removals(), id -> true));
        assertTrue(prefs.read(file, catalog, id -> true).disabled().isEmpty());
    }

    @Test public void bothMapSystemsOnFirstLoginDoNotBypassAddonGuardOrCrash() {
        var maps = new OptionalMods(List.of(item("journeymap", "map.jar"),
                item("xaerominimap", "mini.jar"), item("xaeroworldmap", "world.jar"),
                item("addon", "extra.jar", "journeymap")));
        var initial = new ModChoices(maps,
                Set.of("journeymap", "xaerominimap", "xaeroworldmap", "addon"), true);
        assertEquals("addon", ChoiceMenu.mapConflict(initial, initial.combine(Set.of(), Set.of()), id -> true));
        assertNull(ChoiceMenu.mapConflict(initial, initial.combine(Set.of("journeymap"), initial.extraIds()), id -> true));
    }

    @Test public void fullMapCatalogKeepsBothInstalledSystemsOnDisplaySwitch() throws Exception {
        var file = root.getRoot().toPath().resolve("switch.properties");
        var maps = new OptionalMods(List.of(item("journeymap", "map.jar"),
                item("xaerominimap", "mini.jar"), item("xaeroworldmap", "world.jar"),
                item("jmi", "addon.jar", "journeymap"), item("moreoverlays", "extra.jar")));
        var original = new ModChoices(maps, Set.of("journeymap", "jmi", "moreoverlays"), false);
        original.save(file);
        var next = original.combine(Set.of("xaerominimap", "xaeroworldmap"), original.extraIds());
        var draft = new ChoiceDraft(file, original, next, List.of());
        var preview = draft.preview(id -> true);
        assertTrue(preview.disabled().isEmpty());
        assertTrue(preview.removals().isEmpty());
        assertTrue(draft.commit(prefs, preview.disabled(), preview.removals(), id -> true));
        assertEquals(preview, prefs.read(file, maps, id -> true));
    }

    private static Pack.Entry entry(String name) {
        return new Pack.Entry(name, 123, "a".repeat(64));
    }

    private static OptionalMods.Item item(String id, String name, String... needs) {
        return new OptionalMods.Item(id, id, entry(name), List.of(needs));
    }
}
