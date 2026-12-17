package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.junit.Test;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class OptionalModsScreenTest {
    @Test public void firstVisitShowsOnlyNewOptionalModsInServerOrder() {
        var controlling = mod("controlling");
        var searchables = mod("searchables");
        var overlays = mod("moreoverlays");
        var offered = List.of(controlling, searchables, overlays);

        assertEquals(List.of(controlling, overlays),
                OptionalModsScreen.filterOptions(offered, Set.of("moreoverlays", "controlling", "jmi")));
        assertSame(offered, OptionalModsScreen.filterOptions(offered, Set.of()));
        assertSame(offered, OptionalModsScreen.filterOptions(offered, Set.of("oldmod")));
    }

    @Test public void clippedRowsCannotInterceptTheHeaderFooterOrScrollbar() {
        var first = new OptionalPanel.Hit("mod:one", 10, 62, 300, 48);
        var last = new OptionalPanel.Hit("mod:two", 10, 110, 300, 60);
        var next = new OptionalPanel.Hit("next", 200, 150, 80, 35);
        var layout = new OptionalPanel.Layout(List.of(first, last, next), 10, 90, 300, 60, 108, 28, 105, 30);
        assertEquals("", layout.target(44, 73));
        assertEquals("mod:one", layout.target(44, 90));
        assertEquals("next", layout.target(222, 155));
        assertTrue(layout.onTrack(313, 112));
        assertEquals("", layout.target(309, 112));
        assertEquals(0, layout.reveal(first));
        assertEquals(48, layout.reveal(last));
        assertEquals(28, layout.reveal(next));
        assertEquals(0, layout.dragged(-50, 5));
        assertEquals(48, layout.dragged(300, 5));
        assertSame(next, layout.move(first.id(), -1));
        assertSame(first, layout.move(next.id(), 1));
        assertSame(first, layout.move("removed", 1));
    }

    @Test public void requiredCountHasRussianAndEnglishPluralForms() {
        assertEquals("one", OptionalPanelText.plural(21, true));
        assertEquals("few", OptionalPanelText.plural(24, true));
        for (int n : new int[]{0, 5, 10, 11, 12, 13, 14, 111, 114}) {
            assertEquals("many", OptionalPanelText.plural(n, true));
        }
        assertEquals("one", OptionalPanelText.plural(1, false));
        assertEquals("many", OptionalPanelText.plural(21, false));
    }

    @Test public void marksOnlyPendingDisablesEvenWhenTheJarIsStillPresent() {
        var choices = new ModChoices(new OptionalMods(List.of(mod("overlay"), mod("library"))),
                Set.of("overlay", "library"), false);
        var installed = Set.of("overlay.jar", "library.jar");
        var selection = new ExtraSelection(choices, List.of(), installed);

        selection.toggle("overlay");
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, true, true),
                OptionalModsScreen.downloadSummary(choices, selection.selected(), choices.extraIds(), List.of(), installed, Set.of(), id -> true));

        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, true, false), OptionalModsScreen.downloadSummary(
                choices, selection.selected(), choices.extraIds(), List.of(), installed, Set.of(), id -> false));

        var edited = choices.combine(Set.of(), selection.selected());
        var returned = new ExtraSelection(edited, List.of(), installed, choices.extraIds());
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, true, true), OptionalModsScreen.downloadSummary(
                edited, returned.selected(), choices.extraIds(), List.of(), installed, Set.of(), id -> true));

        selection.toggle("overlay");
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, false, false),
                OptionalModsScreen.downloadSummary(choices, selection.selected(), choices.extraIds(), List.of(), installed, Set.of(), id -> true));

        var relogged = new ExtraSelection(edited, List.of(), installed);
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, false, false), OptionalModsScreen.downloadSummary(
                edited, relogged.selected(), edited.extraIds(), List.of(), installed, Set.of(), id -> true));

        relogged.toggle("overlay");
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, true, false), OptionalModsScreen.downloadSummary(
                edited, relogged.selected(), edited.extraIds(), List.of(), installed, Set.of(), id -> true));
    }

    @Test public void mixedOperationCountsMissingSelectedAndRequiredFilesOnly() {
        var controlling = new OptionalMods.Item("controlling", "Controlling",
                new Pack.Entry("Controlling-neoforge-1.21.1-19.0.7.jar", 4096, "0".repeat(64)), List.of());
        var searchables = new OptionalMods.Item("searchables", "Searchables",
                new Pack.Entry("Searchables-neoforge-1.21.1-1.0.2.jar", 2048, "0".repeat(64)), List.of());
        var required = List.of(mod("present").file(), mod("missing").file());
        var choices = new ModChoices(new OptionalMods(List.of(mod("overlay"), controlling, searchables)),
                Set.of("overlay"), false);
        var installed = Set.of("overlay.jar", "present.jar");
        var selection = new ExtraSelection(choices, required, installed);
        selection.toggle("overlay");
        selection.toggle("controlling");
        assertEquals(new OptionalModsScreen.DownloadSummary(3, 6145, true, true), OptionalModsScreen.downloadSummary(
                choices, selection.selected(), choices.extraIds(), required, installed, Set.of(), id -> true));

        var firstVisit = new ModChoices(choices.catalog(), Set.of(), true);
        assertEquals(new OptionalModsScreen.DownloadSummary(1, 1, false, false), OptionalModsScreen.downloadSummary(
                firstVisit, Set.of(), firstVisit.extraIds(), required, installed, Set.of(), id -> true));
    }

    @Test public void savedOffSearchablesRetainedByAnotherModDoesNotShowASecondBackup() {
        var searchables = new OptionalMods.Item("searchables", "Searchables",
                new Pack.Entry("Searchables-neoforge-1.21.1-1.0.2.jar", 2048, "0".repeat(64)), List.of());
        var choices = new ModChoices(new OptionalMods(List.of(mod("moreoverlays"), searchables)),
                Set.of("moreoverlays"), false);
        var installed = Set.of("moreoverlays.jar", searchables.file().name());
        var reopened = new ExtraSelection(choices, List.of(), installed);
        assertEquals(Set.of("moreoverlays"), reopened.selected());
        assertTrue(reopened.installed("searchables"));
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, false, false), OptionalModsScreen.downloadSummary(
                choices, reopened.selected(), choices.extraIds(), List.of(), installed, Set.of(), id -> true));
    }

    @Test public void escapeCancelsRatherThanApplyingTheSelection() {
        var choices = new ModChoices(new OptionalMods(List.of(mod("overlay"))), Set.of("overlay"), false);
        var canceled = new AtomicInteger();
        var screen = new OptionalModsScreen(choices, true, ids -> fail("Escape applied the draft"),
                null, canceled::incrementAndGet);
        assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
        assertEquals(1, canceled.get());
    }

    private static OptionalMods.Item mod(String id) {
        return new OptionalMods.Item(id, id,
                new Pack.Entry(id + ".jar", 1, "0".repeat(64)), List.of());
    }

}
