package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class ExtraSelectionTest {
    private static final String SEARCHABLES_JAR = "Searchables-neoforge-1.21.1-1.0.2.jar";

    @Test
    public void controllingAddsAndLocksSearchablesEvenWithoutCatalogEdge() {
        var selection = selection(Set.of(), controlling(), searchables(SEARCHABLES_JAR));

        selection.toggle("controlling");
        assertEquals(Set.of("controlling", "searchables"), selection.selected());
        assertEquals(List.of("searchables"), selection.dependencies("controlling"));
        assertEquals(List.of("controlling"), selection.requiredBy("searchables"));
        assertTrue(selection.locked("searchables"));
        selection.toggle("searchables");
        assertEquals(Set.of("controlling", "searchables"), selection.selected());

        selection.toggle("controlling");
        assertEquals(Set.of(), selection.selected());
        assertFalse(selection.locked("searchables"));
    }

    @Test
    public void explicitlySelectedLibrarySurvivesLastConsumer() {
        var selection = selection(Set.of(), controlling(), searchables(SEARCHABLES_JAR));

        selection.toggle("searchables");
        selection.toggle("controlling");
        selection.toggle("controlling");
        assertEquals(Set.of("searchables"), selection.selected());
        assertFalse(selection.locked("searchables"));
        selection.toggle("searchables");
        assertEquals(Set.of(), selection.selected());
    }

    @Test
    public void onlyNewAutomaticLibraryIsNestedInControlling() {
        var mods = new OptionalMods(List.of(controlling(), searchables(SEARCHABLES_JAR)));
        var draft = new ModChoices(mods, Set.of(), false);
        var newLibrary = new ExtraSelection(draft, List.of(), Set.of());
        assertFalse(newLibrary.showOption("searchables"));
        assertEquals(1L, newLibrary.automaticDependencyBytes("controlling"));

        var installedLibrary = new ExtraSelection(draft, List.of(), Set.of(SEARCHABLES_JAR));
        assertTrue(installedLibrary.showOption("searchables"));
        assertEquals(0L, installedLibrary.automaticDependencyBytes("controlling"));

        var savedLibrary = selection(Set.of("searchables"), controlling(), searchables(SEARCHABLES_JAR));
        assertTrue(savedLibrary.showOption("searchables"));
        savedLibrary.toggle("searchables");
        assertEquals(Set.of(), savedLibrary.selected());
        assertTrue(selection(Set.of(), searchables(SEARCHABLES_JAR)).showOption("searchables"));
    }

    @Test
    public void clearAllFromPartialSelectionClearsHiddenChoicesButNotMapDependencies() {
        var selection = selection(Set.of("journeymap", "controlling"), item("journeymap", "maplib"),
                item("maplib"), controlling(), searchables(SEARCHABLES_JAR), item("moreoverlays"));
        assertTrue(selection.hasClearableChoices());
        assertFalse(selection.selected().contains("moreoverlays"));

        selection.selectAll(false);

        assertFalse(selection.hasClearableChoices());
        assertEquals(Set.of("journeymap", "maplib"), selection.selected());
        assertTrue(selection.locked("maplib"));
    }

    @Test
    public void multipleConsumersAndTransitiveDependenciesShareOneLibrary() {
        var selection = selection(Set.of(), item("overlay", "controlling"),
                item("lookup", "searchables"), searchables(SEARCHABLES_JAR), controlling());

        selection.toggle("overlay");
        selection.toggle("lookup");
        assertEquals(Set.of("overlay", "lookup", "searchables", "controlling"), selection.selected());
        assertEquals(List.of("lookup", "overlay"), selection.requiredBy("searchables"));
        assertTrue(selection.locked("controlling"));

        selection.toggle("overlay");
        assertEquals(Set.of("lookup", "searchables"), selection.selected());
        assertEquals(List.of("lookup"), selection.requiredBy("searchables"));
        selection.toggle("lookup");
        assertEquals(Set.of(), selection.selected());
    }

    @Test
    public void untoggleCycleFromAnExplicitRoot() {
        var selection = selection(Set.of(), item("first", "second"), item("second", "first"));
        selection.toggle("first");
        assertEquals(Set.of("first", "second"), selection.selected());
        assertTrue(selection.locked("second"));
        assertFalse(selection.locked("first"));
        selection.toggle("first");
        assertEquals(Set.of(), selection.selected());

        selection.selectAll(true);
        selection.toggle("second");
        assertEquals(Set.of(), selection.selected());
    }

    @Test
    public void bulkChangesKeepMapAndItsDependencies() {
        var selection = selection(Set.of("journeymap"), item("journeymap", "maplib"),
                item("jmi", "journeymap"), item("maplib"), item("xaerominimap"),
                item("lookup", "maplib"), item("xaeroaddon", "xaerominimap"));

        selection.selectAll(true);
        assertEquals(Set.of("journeymap", "jmi", "maplib", "lookup"), selection.selected());
        assertTrue(selection.unavailable("xaeroaddon"));
        assertTrue(selection.locked("maplib"));
        selection.selectAll(false);
        assertEquals(Set.of("journeymap", "jmi", "maplib"), selection.selected());
        selection.toggle("maplib");
        assertEquals(Set.of("journeymap", "jmi", "maplib"), selection.selected());
    }

    @Test
    public void missingOrIncompatibleSearchablesDisablesControllingAndItsConsumers() {
        var missing = new ExtraSelection(new ModChoices(
                new OptionalMods(List.of(controlling(), item("overlay", "controlling"))),
                Set.of("controlling", "overlay"), false), List.of(), Set.of(SEARCHABLES_JAR));
        var incompatible = selection(Set.of("controlling", "overlay"), controlling("searchables"),
                item("overlay", "controlling"), searchables("Searchables-neoforge-1.21.1-1.0.1-beta.2.jar"));
        for (var selection : List.of(missing, incompatible)) {
            assertTrue(selection.unavailable("controlling"));
            assertTrue(selection.unavailable("overlay"));
            assertFalse(selection.selected().contains("controlling"));
            selection.toggle("controlling");
            selection.selectAll(true);
            assertFalse(selection.selected().contains("controlling"));
            assertFalse(selection.selected().contains("overlay"));
        }
    }

    @Test
    public void anEdgeDoesNotProveTheVersionOfARenamedLibrary() {
        var selection = selection(Set.of("controlling"), controlling("searchables"), searchables("searchables.jar"));
        assertFalse(selection.selected().contains("controlling"));
        assertTrue(selection.unavailable("controlling"));

        var withoutEdge = selection(Set.of("controlling"), controlling(), searchables("searchables.jar"));
        assertTrue(withoutEdge.unavailable("controlling"));
    }

    @Test public void previouslySavedControllingMustBeReviewedWhenLibraryChanges() {
        var draft = new ModChoices(new OptionalMods(List.of(controlling())), Set.of("controlling"), false);
        assertFalse(ExtraSelection.needsReview(draft, List.of(file(SEARCHABLES_JAR))));
        assertTrue(ExtraSelection.needsReview(draft, List.of(file("Searchables-neoforge-1.21.1-1.0.0.jar"))));
        assertTrue(ExtraSelection.needsReview(draft, List.of()));
    }

    @Test public void bulkChangeOfNewModsPreservesHiddenChoicesAndTheirDependencies() {
        var selection = selection(Set.of("controlling"), controlling(), searchables(SEARCHABLES_JAR), item("iris"));
        selection.selectGroup(List.of("iris", "searchables"), true);
        assertEquals(Set.of("controlling", "searchables", "iris"), selection.selected());
        selection.selectGroup(List.of("iris", "searchables"), false);
        assertEquals(Set.of("controlling", "searchables"), selection.selected());
    }

    @Test
    public void requiredSearchablesProvidesTheDependencyWithoutOptionalSelection() {
        var required = file("Searchables-neoforge-1.21.1-1.0.1.jar");
        var draft = new ModChoices(new OptionalMods(List.of(controlling())), Set.of("controlling"), false);
        var selection = new ExtraSelection(draft, List.of(required), Set.of(required.name()));
        assertEquals(Set.of("controlling"), selection.selected());
        assertTrue(selection.required("searchables"));
        assertTrue(selection.locked("searchables"));
        assertTrue(selection.installed("searchables"));
        assertEquals(required, selection.file("searchables"));
        assertEquals(List.of("controlling"), selection.requiredBy("searchables"));

        var oldRequired = new ExtraSelection(draft,
                List.of(file("Searchables-neoforge-1.21.1-1.0.0.jar")), Set.of(required.name()));
        assertTrue(oldRequired.unavailable("controlling"));
        assertFalse(oldRequired.installed("searchables"));
        assertEquals(Set.of(), oldRequired.selected());
    }

    private static ExtraSelection selection(Set<String> selected, OptionalMods.Item... items) {
        return new ExtraSelection(new ModChoices(new OptionalMods(List.of(items)), selected, false),
                List.of(), Set.of());
    }

    private static OptionalMods.Item controlling(String... requires) {
        return new OptionalMods.Item("controlling", "Controlling",
                file("Controlling-neoforge-1.21.1-19.0.7.jar"), List.of(requires));
    }

    private static OptionalMods.Item searchables(String filename) {
        return new OptionalMods.Item("searchables", "Searchables", file(filename), List.of());
    }

    private static OptionalMods.Item item(String id, String... requires) {
        return new OptionalMods.Item(id, id, file(id + ".jar"), List.of(requires));
    }

    private static Pack.Entry file(String filename) {
        return new Pack.Entry(filename, 1, "a".repeat(64));
    }
}
