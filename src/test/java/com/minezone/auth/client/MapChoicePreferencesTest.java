package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.ModInventory;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import com.minezone.auth.early.UpdatePeer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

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

    @Test public void bothLoadedStillRequireAnExplicitFirstChoice() throws Exception {
        var file = temporary.getRoot().toPath().resolve("unconfigured.properties");
        var current = ModChoices.readMaps(file, catalog, ModChoices.MAP_IDS::contains);
        assertTrue(current.mapPrompt());
        assertEquals(MapPresentation.UNMANAGED, MapPresentation.of(current, ModChoices.MAP_IDS::contains));
        assertThrows(IllegalArgumentException.class, () -> current.saveMaps(file));
        assertFalse(Files.exists(file));
    }

    @Test public void installingXaeroKeepsJourneyMapAndJmi() throws Exception {
        installAndSwitch(Set.of("journeymap", "jmi"), xaero);
    }

    @Test public void installingJourneyMapAndJmiKeepsBothXaeroMods() throws Exception {
        installAndSwitch(xaero, Set.of("journeymap", "jmi"));
    }

    @Test public void installingEitherMapKeepsTheOtherWhenJmiIsNotOffered() throws Exception {
        installAndSwitch(journey, xaero);
        installAndSwitch(xaero, journey);
    }

    @Test public void choosingTheFirstMapOnACleanClientOnlyOffersThatBundle() throws Exception {
        var file = temporary.getRoot().toPath().resolve("first-map.properties");
        var mods = temporary.newFolder().toPath();
        var original = session.read(file, catalog, id -> false).choices();
        assertTrue(original.mapPrompt());
        assertEquals(ChoiceMenu.Step.DOWNLOAD, ChoiceMenu.nextStep(original, xaero, id -> false, id -> true));

        var selection = new ModChoices(catalog, original.mapBundle(xaero), false);
        session.save(file, original, selection, false);
        var login = session.read(file, catalog, id -> false);
        assertFalse(login.choices().mapPrompt());
        assertEquals(catalog.selected(xaero), downloads(mods, login.choices()));
    }

    private void installAndSwitch(Set<String> initial, Set<String> additional) throws Exception {
        var root = temporary.newFolder().toPath();
        var mods = Files.createDirectory(root.resolve("mods"));
        var offered = Files.createDirectory(root.resolve("offered"));
        var file = root.resolve("dual.properties");
        var both = new HashSet<>(initial);
        both.addAll(additional);
        var items = new ArrayList<OptionalMods.Item>();
        for (String id : both) {
            var name = id + ".jar";
            var source = jar(offered.resolve(name), id);
            var entry = new Pack.Entry(name, Files.size(source), Pack.hash(source));
            var requires = id.equals("jmi") ? List.of("journeymap") : List.<String>of();
            items.add(new OptionalMods.Item(id, id, entry, requires));
            if (initial.contains(id)) Files.copy(source, mods.resolve(name));
        }
        var full = new OptionalMods(items);
        var current = new ModChoices(full, initial, false);
        current.saveMaps(file);
        var additionalMaps = new ModChoices(full, additional, false).maps();
        assertEquals(ChoiceMenu.Step.DOWNLOAD, ChoiceMenu.nextStep(current, additionalMaps,
                initial::contains, id -> !initial.contains(id)));

        var next = new ModChoices(full, current.mapBundle(additionalMaps), false);
        session.save(file, current, next, true);
        var deferred = session.read(file, full, initial::contains);
        assertEquals(current, deferred.choices());
        assertTrue(deferred.removals().isEmpty());
        assertTrue(downloads(mods, deferred.choices()).isEmpty());
        assertEquals(next, new MapChoicePreferences().read(file, full, initial::contains).choices());

        session.save(file, current, next, false);
        var install = session.read(file, full, initial::contains);
        assertEquals(additional, install.choices().selected());
        var downloads = downloads(mods, install.choices());
        assertEquals(full.selected(additional), downloads);
        assertTrue("Installing a second map must not move the active map to backup", install.removals().isEmpty());
        assertTrue(ModInventory.mapRemovals(mods, install.removals()).isEmpty());
        assertTrue(ModInventory.backups(mods, next.managed(List.of()), downloads, offered).isEmpty());
        assertEquals(initial.size(), ModInventory.mapRemovals(mods, ModChoices.MAP_IDS).size());
        for (var entry : downloads) Files.copy(offered.resolve(entry.name()), mods.resolve(entry.name()));
        assertEquals(ChoiceMenu.Step.RESTART, ChoiceMenu.nextStep(next, additionalMaps,
                initial::contains, id -> false));

        // One fresh launch loads both families. Subsequent choices reuse this session.
        var restarted = new MapChoicePreferences();
        current = restarted.read(file, full, both::contains).choices();
        assertEquals(next, current);
        for (var selected : List.of(initial, additional)) {
            var maps = new ModChoices(full, selected, false).maps();
            assertEquals(ChoiceMenu.Step.SAVE, ChoiceMenu.nextStep(current, maps, both::contains, id -> false));
            next = new ModChoices(full, current.mapBundle(maps), false);
            restarted.save(file, current, next, false);
            var login = restarted.read(file, full, both::contains);
            assertEquals(next, login.choices());
            assertEquals(selected, login.choices().selected());
            assertTrue(login.removals().isEmpty());
            assertTrue(downloads(mods, login.choices()).isEmpty());
            assertEquals(maps.equals(journey) ? MapPresentation.JOURNEY : MapPresentation.XAERO,
                    MapPresentation.of(login.choices(), both::contains));
            current = next;
        }
    }

    private static Path jar(Path path, String id) throws Exception {
        String descriptor = "[[mods]]\nmodId=\"" + id + "\"\nversion=\"1\"\n";
        if (id.equals("jmi"))
            descriptor += "[[dependencies.jmi]]\nmodId=\"journeymap\"\ntype=\"required\"\nside=\"CLIENT\"\n";
        try (var out = new JarOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new JarEntry("META-INF/neoforge.mods.toml"));
            out.write(descriptor.getBytes(StandardCharsets.UTF_8));
        }
        return path;
    }

    @Test public void addingJourneyKeepsAnOlderPartialXaeroUntilThePlayerCompletesIt() throws Exception {
        for (String component : xaero) {
            var root = temporary.newFolder().toPath();
            var mods = Files.createDirectory(root.resolve("mods"));
            jar(mods.resolve("previous.jar"), component);
            var file = root.resolve("choice.properties");
            var selected = new ModChoices(catalog, journey, false);
            selected.saveMaps(file);
            var plan = session.read(file, catalog, component::equals);
            assertTrue(ModInventory.mapRemovals(mods, plan.removals()).isEmpty());
            assertEquals(catalog.selected(journey), downloads(mods, plan.choices()));
            var after = Set.of("journeymap", component);
            assertFalse(MapChoicePreferences.bothAvailable(catalog, after::contains));
            assertEquals(MapPresentation.JOURNEY, MapPresentation.of(selected, after::contains));
            assertEquals(ChoiceMenu.Step.SAVE, ChoiceMenu.nextStep(selected, journey,
                    after::contains, id -> !after.contains(id)));
            assertEquals(ChoiceMenu.Step.DOWNLOAD, ChoiceMenu.nextStep(selected, xaero,
                    after::contains, id -> !after.contains(id)));
        }
    }

    @Test public void updatingAnotherModDoesNotBackUpTheFirstMap() throws Exception {
        var root = temporary.newFolder().toPath();
        var mods = Files.createDirectory(root.resolve("mods"));
        var staging = Files.createDirectory(root.resolve("staging"));
        jar(mods.resolve("first.jar"), "journeymap");
        jar(mods.resolve("integration.jar"), "jmi");
        jar(mods.resolve("kit-old.jar"), "minezone_ui_kit");
        var needed = new ArrayList<Pack.Entry>();
        for (String id : List.of("minezone_ui_kit", "xaerominimap", "xaeroworldmap")) {
            var source = jar(staging.resolve(id + "-new.jar"), id);
            needed.add(new Pack.Entry(source.getFileName().toString(), Files.size(source), Pack.hash(source)));
        }
        assertTrue(ModInventory.backups(mods, needed, needed, null).isEmpty());
        var found = ModInventory.backups(mods, needed, needed, staging);
        assertEquals(List.of("kit-old.jar"), found.stream().map(Pack.Backup::name).toList());
    }

    private static List<Pack.Entry> downloads(Path mods, ModChoices choice) throws Exception {
        return UpdatePeer.missing(mods, Pack.encode(choice.managed(List.of())));
    }

    @Test public void missingOrPartialBundlesKeepTheUpdaterPath() {
        var choice = new ModChoices(catalog, journey, false);
        for (String missing : ModChoices.MAP_IDS) {
            var desired = missing.equals("journeymap") ? journey : xaero;
            assertTrue(ChoiceMenu.needsRestart(choice, desired, id -> !missing.equals(id)));
            var incomplete = new ModChoices(catalog, desired, false);
            assertEquals(MapPresentation.UNMANAGED, MapPresentation.of(incomplete, id -> !missing.equals(id)));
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
        assertTrue(session.read(first, catalog, journey::contains).removals().isEmpty());
    }
}
