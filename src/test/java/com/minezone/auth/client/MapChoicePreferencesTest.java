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

public class MapChoicePreferencesTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final Set<String> journey = Set.of("journeymap");
    private final Set<String> xaero = Set.of("xaerominimap", "xaeroworldmap");
    private final OptionalMods catalog = new OptionalMods(ModChoices.MAP_IDS.stream().map(id ->
            new OptionalMods.Item(id, id, new Pack.Entry(id + ".jar", 1, "0".repeat(64)), List.of())).toList());
    private final MapChoicePreferences session = new MapChoicePreferences();

    @Test public void deferredChoiceSurvivesLaunchAndStaysScopedToItsServer() throws Exception {
        var root = temporary.getRoot().toPath();
        var first = root.resolve("first.properties");
        var second = root.resolve("second.properties");
        var original = new ModChoices(catalog, journey, false);
        var pending = new ModChoices(catalog, xaero, false);
        original.saveMaps(first);
        pending.saveMaps(second);
        session.save(first, original, pending, true);

        assertEquals(original, session.read(first, catalog, journey::contains).choices());
        assertEquals(pending, session.display(first, original));
        assertEquals(pending, session.read(second, catalog, journey::contains).choices());
        assertEquals(pending, new MapChoicePreferences().read(first, catalog, journey::contains).choices());

        var none = new ModChoices(catalog, Set.of(), false);
        session.save(first, original, none, true);
        assertEquals(original, session.read(first, catalog, journey::contains).choices());
        assertEquals(none, session.display(first, original));
        session.save(first, original, pending, false);
        assertEquals(pending, session.read(first, catalog, journey::contains).choices());
    }

    @Test public void firstLoginCanKeepACompatibleLoadedMapWithoutAuthorizingRemoval() throws Exception {
        var file = temporary.getRoot().toPath().resolve("new-server.properties");
        var original = ModChoices.readMaps(file, catalog, journey::contains);
        assertTrue(original.mapPrompt());
        session.save(file, original, new ModChoices(catalog, xaero, false), true);

        var current = session.read(file, catalog, journey::contains);
        assertEquals(journey, current.choices().maps());
        assertFalse(current.choices().mapPrompt());
        assertTrue(current.removals().isEmpty());
        assertTrue(session.read(file, catalog, ModChoices.MAP_IDS::contains).choices().mapPrompt());
    }

    @Test public void deferralUsesTheLoadedMapEvenWhenThePreviousSavedChoiceDiffers() throws Exception {
        var file = temporary.getRoot().toPath().resolve("server.properties");
        var previous = new ModChoices(catalog, xaero, false);
        previous.saveMaps(file);
        var none = new ModChoices(catalog, Set.of(), false);
        session.save(file, previous, none, true);

        var plan = session.read(file, catalog, journey::contains);
        assertEquals(journey, plan.choices().maps());
        assertFalse(plan.choices().mapPrompt());
        assertTrue(plan.removals().isEmpty());
        assertEquals(none, new MapChoicePreferences().read(file, catalog, journey::contains).choices());
    }

    @Test public void failedWriteDoesNotScheduleDeferral() throws Exception {
        var root = temporary.getRoot().toPath();
        var file = root.resolve("invalid.properties");
        Files.createDirectory(file);
        var original = new ModChoices(catalog, journey, false);
        var pending = new ModChoices(catalog, xaero, false);
        assertThrows(java.io.IOException.class, () -> session.save(file, original, pending, true));
        assertEquals(original, session.display(file, original));
    }

    @Test public void restartDecisionFollowsLoadedModsAndIgnoresMapsOutsideTheCatalog() {
        var choice = new ModChoices(catalog, xaero, false);
        assertTrue(ChoiceMenu.needsRestart(choice, xaero, journey::contains));
        assertTrue(ChoiceMenu.needsRestart(choice, xaero, "xaerominimap"::equals));
        assertFalse(ChoiceMenu.needsRestart(choice, xaero, xaero::contains));

        var journeyOnly = new OptionalMods(catalog.items().stream().filter(item -> journey.contains(item.id())).toList());
        assertFalse(ChoiceMenu.needsRestart(new ModChoices(journeyOnly, Set.of(), false), Set.of(), xaero::contains));
    }

    @Test public void bothLoadedSwitchInEitherDirectionWithoutRemovingMapsOrJmi() throws Exception {
        var items = new java.util.ArrayList<>(catalog.items());
        items.add(new OptionalMods.Item("jmi", "JMI", new Pack.Entry("jmi.jar", 1, "1".repeat(64)), List.of("journeymap")));
        var full = new OptionalMods(items);
        var file = temporary.getRoot().toPath().resolve("dual.properties");
        var current = ModChoices.readMaps(file, full, id -> true);
        assertTrue(current.mapPrompt());
        assertEquals(MapPresentation.UNMANAGED, MapPresentation.of(current, id -> true));
        for (var selected : List.of(journey, xaero, journey, xaero)) {
            assertFalse(ChoiceMenu.needsRestart(current, selected, id -> true));
            var next = new ModChoices(full, current.mapBundle(selected), false);
            session.save(file, current, next, false);
            var login = new MapChoicePreferences().read(file, full, id -> true);
            assertEquals(next, login.choices());
            assertEquals(selected.equals(journey), next.selected().contains("jmi"));
            assertTrue(login.removals().isEmpty());
            assertEquals(selected.equals(journey) ? MapPresentation.JOURNEY : MapPresentation.XAERO,
                    MapPresentation.of(login.choices(), id -> true));
            current = next;
        }
    }

    @Test public void missingOrPartialBundlesKeepTheUpdaterPath() {
        var choice = new ModChoices(catalog, journey, false);
        for (String missing : ModChoices.MAP_IDS) {
            var desired = missing.equals("journeymap") ? journey : xaero;
            assertTrue(ChoiceMenu.needsRestart(choice, desired, id -> !missing.equals(id)));
            assertEquals(MapPresentation.UNMANAGED, MapPresentation.of(choice, id -> !missing.equals(id)));
            var partial = new OptionalMods(catalog.items().stream().filter(item -> !missing.equals(item.id())).toList());
            assertFalse(MapChoicePreferences.bothAvailable(partial, id -> true));
        }
        assertFalse(MapChoicePreferences.instant(choice, Set.of("xaerominimap"), id -> true));
        assertFalse(MapChoicePreferences.instant(choice, ModChoices.MAP_IDS, id -> true));
    }

    @Test public void noMapStillRequiresConfirmationAndDeferralKeepsActiveMapUntilNextLaunch() throws Exception {
        var file = temporary.getRoot().toPath().resolve("none.properties");
        var active = new ModChoices(catalog, xaero, false);
        var none = new ModChoices(catalog, Set.of(), false);
        assertTrue(ChoiceMenu.needsRestart(active, Set.of(), id -> true));
        session.save(file, active, none, true);
        var deferred = session.read(file, catalog, id -> true);
        assertTrue(deferred.removals().isEmpty());
        assertEquals(active, deferred.choices());
        assertEquals(none, session.display(file, active));
        var after = new MapChoicePreferences().read(file, catalog, id -> true);
        assertEquals(ModChoices.MAP_IDS, after.removals());
        assertEquals(MapPresentation.UNMANAGED, MapPresentation.of(after.choices(), id -> true));
    }

    @Test public void switchingDoesNotAffectOtherServersOrRemoveAnInactiveMapOnRelog() throws Exception {
        var root = temporary.getRoot().toPath();
        var first = root.resolve("first.properties");
        var second = root.resolve("second.properties");
        var a = new ModChoices(catalog, journey, false);
        var b = new ModChoices(catalog, xaero, false);
        a.saveMaps(first);
        b.saveMaps(second);
        assertEquals(a, session.read(first, catalog, id -> true).choices());
        assertEquals(b, session.read(second, catalog, id -> true).choices());
        assertTrue(session.read(first, catalog, id -> true).removals().isEmpty());
        assertTrue(session.read(second, catalog, id -> true).removals().isEmpty());
        assertEquals(xaero, session.read(first, catalog, journey::contains).removals());
    }
}
