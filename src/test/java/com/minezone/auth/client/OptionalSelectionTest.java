package com.minezone.auth.client;

import com.minezone.auth.early.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

public class OptionalSelectionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static OptionalMods.Item item(String id, String... requires) {
        return new OptionalMods.Item(id, id, new Pack.Entry(id + ".jar", 5, "a".repeat(64)), List.of(requires));
    }

    private static OptionalMods catalog(OptionalMods.Item... items) {
        return new OptionalMods(List.of(items));
    }

    @Test public void newOnlyAndDependenciesSurviveVersionAndServerChanges() throws Exception {
        var path = temp.getRoot().toPath().resolve("one.properties");
        var prefs = new MapChoicePreferences();
        var c = catalog(item("searchables"), item("controlling", "searchables"));
        var first = prefs.read(path, c, id -> false);
        assertEquals(Set.of("controlling", "searchables"), first.newIds());
        assertTrue(first.choices().extrasPrompt());
        assertFalse(first.choices().mapPrompt());
        var both = first.choices().toggleExtra(Set.of(), "controlling");
        assertEquals(first.newIds(), both);
        assertEquals(Set.of(), first.choices().toggleExtra(both, "searchables"));
        var chosen = first.choices().combine(Set.of(), both);
        prefs.save(path, first.choices(), chosen, false, id -> false);
        var next = catalog(item("moreoverlays"), new OptionalMods.Item("searchables", "Library",
                new Pack.Entry("searchables-v2.jar", 7, "c".repeat(64)), List.of()), item("controlling", "searchables"));
        var login = prefs.read(path, next, id -> false);
        assertTrue(login.newIds().isEmpty());
        assertFalse(login.choices().prompt());
        assertTrue(login.choices().extras().stream().anyMatch(it -> it.id().equals("moreoverlays")));
        assertFalse(prefs.read(path, next, "moreoverlays"::equals).choices().extraIds().contains("moreoverlays"));
        assertEquals(both, login.choices().extraIds());
        assertEquals(List.of("searchables-v2.jar", "controlling.jar"), login.choices().managed(List.of())
                .stream().map(Pack.Entry::name).toList());
        assertEquals(List.of(1, 2), login.choices().missingMask(List.of(), login.choices().managed(List.of()))
                .stream().boxed().toList());
        prefs.save(path, login.choices(), login.choices().combine(Set.of(), both), false, id -> true);
        assertFalse(prefs.read(path, next, id -> false).choices().prompt());
        assertEquals(3, prefs.read(path.resolveSibling("other.properties"), next, id -> false).newIds().size());
    }

    @Test public void legacyOptOutCannotMoveFilesAndDeselectRequiresInstalledChoice() throws Exception {
        var path = temp.getRoot().toPath().resolve("choices.properties");
        var prefs = new MapChoicePreferences();
        var c = catalog(item("appleskin"), item("mousetweaks"), item("iris"));
        Files.writeString(path, "appleskin=false\nmousetweaks=true\niris=true\n");
        var original = prefs.read(path, c, id -> true);
        assertTrue(original.disabled().isEmpty());
        var empty = original.choices().combine(Set.of(), Set.of());
        prefs.save(path, original.choices(), empty, false, id -> !id.equals("iris"));
        assertEquals(Set.of("mousetweaks"), prefs.read(path, c, id -> true).disabled());
        assertTrue(prefs.read(path, c, id -> false).disabled().isEmpty());
        prefs.save(path, empty, original.choices(), false, id -> true);
        assertTrue(prefs.read(path, c, id -> true).disabled().isEmpty());
    }

    @Test public void deferredBackupRemainsVisibleWhenReopeningTheChooser() throws Exception {
        var file = temp.getRoot().toPath().resolve("choices.properties");
        var mods = temp.newFolder("mods").toPath();
        var overlay = archive(mods.resolve("renamed-overlay.jar"), "moreoverlays", "");
        var searchables = archive(mods.resolve("Searchables-neoforge-1.21.1-1.0.2.jar"), "searchables", "");
        var journeyMap = archive(mods.resolve("journeymap.jar"), "journeymap", "");
        archive(mods.resolve("local-addon.jar"), "localaddon", """
                [[dependencies.localaddon]]
                modId="searchables"
                type="required"
                """);
        var catalog = catalog(item("journeymap"), item("moreoverlays"), new OptionalMods.Item("searchables", "Searchables",
                new Pack.Entry(searchables.getFileName().toString(), Files.size(searchables), Pack.hash(searchables)), List.of()));
        var paths = Map.of("journeymap", journeyMap, "moreoverlays", overlay, "searchables", searchables);
        var extras = Set.of("moreoverlays", "searchables");
        var before = new ModChoices(catalog, paths.keySet(), false);
        before.save(file);
        new MapChoicePreferences().save(file, before, before.combine(before.maps(), Set.of()), true, paths::containsKey);

        var preferences = new MapChoicePreferences();
        var login = preferences.read(file, catalog, paths::containsKey);
        assertEquals(Set.of(), login.choices().extraIds());
        assertEquals(extras, login.disabled());
        var plan = ModInventory.optionalChoiceBackups(mods, catalog, login.disabled(), List.of());
        assertEquals(List.of("renamed-overlay.jar"), plan.stream().map(Pack.Backup::name).toList());
        var pendingBackups = ChoiceMenu.plannedExtraBackups(login.disabled(), plan,
                id -> paths.get(id).getFileName().toString());
        assertEquals(Set.of("moreoverlays"), pendingBackups);
        var currentFiles = Set.of(searchables.getFileName().toString());
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, false, true), OptionalModsScreen.downloadSummary(
                login.choices(), Set.of(), login.choices().extraIds(), List.of(), currentFiles,
                pendingBackups, paths::containsKey));
        assertEquals(new OptionalModsScreen.DownloadSummary(1, 5, false, true), OptionalModsScreen.downloadSummary(
                login.choices(), Set.of(), login.choices().extraIds(), List.of(item("requiredcore").file()), currentFiles,
                pendingBackups, paths::containsKey));
        assertEquals(new OptionalModsScreen.DownloadSummary(1, 5, true, false), OptionalModsScreen.downloadSummary(
                login.choices(), Set.of("moreoverlays"), login.choices().extraIds(), List.of(), currentFiles,
                pendingBackups, paths::containsKey));

        var newItems = new ArrayList<>(catalog.items());
        newItems.add(item("xaerominimap"));
        var newMapLogin = preferences.read(file, new OptionalMods(newItems), paths::containsKey);
        assertTrue(newMapLogin.choices().mapPrompt());
        var earlyBackups = UpdateSession.previewPendingExtraBackups(mods, newMapLogin.choices().catalog(),
                newMapLogin.removals(), newMapLogin.disabled(), id -> paths.get(id).getFileName().toString());
        assertEquals(Set.of("moreoverlays"), earlyBackups);
        var keptMap = newMapLogin.choices().combine(Set.of("journeymap"), newMapLogin.choices().extraIds());
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, false, true), OptionalModsScreen.downloadSummary(
                keptMap, keptMap.selected(), newMapLogin.choices().extraIds(), List.of(),
                Set.of(journeyMap.getFileName().toString(), searchables.getFileName().toString()),
                earlyBackups, paths::containsKey));

        // After the successful backup the retained dependency still has a saved marker.
        Files.move(overlay, temp.getRoot().toPath().resolve(overlay.getFileName()));
        var relogged = preferences.read(file, catalog, "searchables"::equals);
        assertEquals(Set.of("searchables"), relogged.disabled());
        var nextPlan = ModInventory.optionalChoiceBackups(mods, catalog, relogged.disabled(), List.of());
        assertTrue(nextPlan.isEmpty());
        var nextBackups = ChoiceMenu.plannedExtraBackups(relogged.disabled(), nextPlan,
                id -> paths.get(id).getFileName().toString());
        assertEquals(new OptionalModsScreen.DownloadSummary(0, 0, false, false), OptionalModsScreen.downloadSummary(
                relogged.choices(), Set.of(), relogged.choices().extraIds(), List.of(), currentFiles,
                nextBackups, "searchables"::equals));
    }

    @Test public void optionalBackupPreviewToleratesUnavailableInventory() throws Exception {
        var unavailable = temp.newFile("not-a-mods-directory").toPath();
        var catalog = catalog(item("moreoverlays"));
        assertTrue(UpdateSession.previewPendingExtraBackups(unavailable, catalog, Set.of(), Set.of("moreoverlays"),
                id -> { throw new AssertionError("No verified backup"); }).isEmpty());
    }

    private static Path archive(Path path, String id, String dependencies) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            String descriptor = "[[mods]]\nmodId=\"%s\"\nversion=\"1.0.2\"\n".formatted(id) + dependencies;
            zip.write(descriptor.getBytes(StandardCharsets.UTF_8));
        }
        return path;
    }

    @Test public void switchingMapsDoesNotDropExtrasAndDeferralSurvivesRebuiltJars() throws Exception {
        var path = temp.getRoot().toPath().resolve("maps.properties");
        var prefs = new MapChoicePreferences();
        var c = catalog(item("journeymap"), item("jmi", "journeymap"), item("xaerominimap"),
                item("xaeroworldmap"), item("appleskin"));
        var current = new ModChoices(c, Set.of("journeymap", "jmi", "appleskin"), false);
        current.save(path);
        var other = current.combine(ModChoices.xaero(c), current.extraIds());
        assertEquals(Set.of("appleskin", "xaerominimap", "xaeroworldmap"), other.selected());
        prefs.save(path, current, other, true);
        var changed = new OptionalMods(c.items().stream().map(it -> new OptionalMods.Item(it.id(), it.title(),
                new Pack.Entry("new-" + it.file().name(), 7, "b".repeat(64)), it.requires())).toList());
        var login = prefs.read(path, changed, current.selected()::contains);
        assertFalse(login.choices().prompt());
        assertEquals(current.selected(), login.choices().selected());
        assertEquals(other.selected(), new MapChoicePreferences().read(path, changed, id -> true).choices().selected());
        assertTrue(login.removals().isEmpty());
        assertTrue(login.disabled().isEmpty());
    }

    @Test public void mapChangeCannotAuthorizeBackingUpItsAddons() throws Exception {
        var path = temp.getRoot().toPath().resolve("saved.properties");
        var prefs = new MapChoicePreferences();
        var c = catalog(item("journeymap"), item("xaerominimap"), item("addon", "journeymap"));
        var current = new ModChoices(c, Set.of("journeymap", "addon"), false);
        var noMap = current.combine(Set.of(), current.extraIds());
        assertEquals("addon", ChoiceMenu.mapConflict(current, noMap, id -> true));
        assertNull(ChoiceMenu.mapConflict(current, noMap, id -> false));
        assertNull(ChoiceMenu.mapConflict(current, current, id -> true));
        current.save(path);
        prefs.save(path, current, current.combine(Set.of("xaerominimap"), current.extraIds()), false, id -> true);
        var result = prefs.read(path, c, id -> true);
        assertTrue(result.disabled().isEmpty());
        assertFalse(result.choices().extraIds().contains("addon"));
    }

    @Test public void deferralAndLoginNewItemsDoNotInterfere() throws Exception {
        var path = temp.getRoot().toPath().resolve("deferred.properties");
        var prefs = new MapChoicePreferences();
        var c = catalog(item("appleskin"));
        var previous = new ModChoices(c, Set.of("appleskin"), false);
        previous.save(path);
        prefs.save(path, previous, previous.combine(Set.of(), Set.of()), true);
        var next = catalog(item("appleskin"), item("mousetweaks"));
        var login = prefs.read(path, next, "appleskin"::equals);
        assertTrue(login.newIds().isEmpty());
        assertFalse(login.choices().prompt());
        assertEquals(Set.of("appleskin"), login.choices().extraIds());
        var now = prefs.read(path, next, "appleskin"::equals);
        assertTrue(now.disabled().isEmpty());
        assertFalse(now.choices().prompt());
        var after = new MapChoicePreferences().read(path, next, "appleskin"::equals);
        assertEquals(Set.of("appleskin"), after.disabled());
        assertFalse(after.choices().prompt());
    }

    @Test public void firstOfferPreservesInstalledChoicesAndNewDependencyOfSelectedModRequiresReview() throws Exception {
        var path = temp.getRoot().toPath().resolve("profile.properties");
        var prefs = new MapChoicePreferences();
        var c = catalog(item("first"), item("second"), item("third"));
        var first = prefs.read(path, c, id -> true);
        assertTrue(first.choices().extrasPrompt());
        assertEquals(Set.of("first", "second", "third"), first.choices().extraIds());
        assertFalse(Files.exists(path));
        new ModChoices(c, Set.of("first", "third"), false).save(path);
        var updated = catalog(item("first", "second"), item("second"), item("third"));
        var plan = prefs.read(path, updated, id -> true);
        assertTrue(plan.choices().extrasPrompt());
        assertEquals(Set.of("second"), plan.newIds());
        prefs.save(path, plan.choices(), plan.choices().combine(Set.of(), Set.of("first", "third")), false, id -> true);
        assertFalse(prefs.read(path, updated, id -> true).choices().extrasPrompt());
    }

    @Test public void emptyConfirmationSurvivesMapsOnlyCatalogButCancellationDoesNotSave() throws Exception {
        var path = temp.getRoot().toPath().resolve("same-server-pin-a.properties");
        var otherPin = path.resolveSibling("same-server-pin-b.properties");
        var prefs = new MapChoicePreferences();
        var maps = catalog(item("journeymap"));
        var firstMaps = prefs.read(path, maps, id -> false);
        assertTrue(firstMaps.choices().mapPrompt());
        assertFalse(firstMaps.choices().extrasPrompt());
        prefs.save(path, firstMaps.choices(), firstMaps.choices().combine(Set.of(), Set.of()), false, id -> false);
        var mapsOnly = Files.readString(path);

        var combined = catalog(item("journeymap"), item("searchables"), item("controlling", "searchables"));
        var first = prefs.read(path, combined, id -> false);
        assertTrue(first.choices().extrasPrompt());
        assertTrue(first.choices().selected().isEmpty());
        assertEquals(mapsOnly, Files.readString(path));
        assertTrue(prefs.read(path, combined, id -> false).choices().extrasPrompt());

        prefs.save(path, first.choices(), first.choices().combine(Set.of(), Set.of()), false, id -> false);
        var later = new MapChoicePreferences();
        var justMaps = later.read(path, maps, id -> false);
        assertFalse(justMaps.choices().prompt());
        justMaps.choices().saveMaps(path);
        var newOffer = catalog(item("journeymap"), item("searchables"), item("controlling", "searchables"),
                item("moreoverlays"));
        var login = later.read(path, newOffer, id -> false);
        assertFalse(login.choices().prompt());
        assertTrue(login.choices().selected().isEmpty());
        assertTrue(login.newIds().isEmpty());
        assertTrue(later.read(otherPin, newOffer, id -> false).choices().extrasPrompt());
    }

    @Test public void newDependencyMayRequireReviewEvenIfAbsentFromPriorOffers() throws Exception {
        var path = temp.getRoot().toPath().resolve("dependency.properties");
        var prefs = new MapChoicePreferences();
        var previous = catalog(item("addon"));
        new ModChoices(previous, Set.of("addon"), false).save(path);
        var changed = catalog(item("addon", "library"), item("library"));
        var plan = prefs.read(path, changed, id -> true);
        assertTrue(plan.choices().extrasPrompt());
        assertEquals(Set.of("library"), plan.newIds());
        assertTrue(plan.disabled().isEmpty());
    }
}
