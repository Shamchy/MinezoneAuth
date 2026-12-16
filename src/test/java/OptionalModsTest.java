import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class OptionalModsTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void offersEachMapIndependently() throws IOException {
        var journey = jar("journey.jar", "journeymap", "");
        var minimap = jar("mini.jar", "xaerominimap", "");
        var worldMap = jar("world.jar", "xaeroworldmap", "");
        var mapSync = jar("sync.jar", "journeymap_waypoint_sync",
                dependency("journeymap_waypoint_sync", "journeymap", "optional", "CLIENT"));
        var all = List.of(journey, minimap, worldMap, mapSync);

        var catalog = OptionalMods.load(config(), all);

        assertEquals(List.of(mapSync), catalog.required(all));
        assertEquals(List.of(worldMap), catalog.selected(Set.of("xaeroworldmap")));
        assertEquals(Set.of("xaeroworldmap"), catalog.resolve(Set.of("xaeroworldmap", "stale")));
        assertTrue(catalog.selected(Set.of()).isEmpty());
        assertEquals(catalog, OptionalMods.decode(catalog.encode()));
        assertArrayEquals(catalog.encode(), OptionalMods.load(config(), all).encode());
    }

    @Test public void keepsClientDependenciesOfRequiredModsThroughTransitiveEdges() throws IOException {
        var journey = jar("journey.jar", "journeymap", "");
        var minimap = jar("mini.jar", "xaerominimap", "");
        var worldMap = jar("world.jar", "xaeroworldmap", "");
        var mapSync = jar("sync.jar", "journeymap_waypoint_sync",
                dependency("journeymap_waypoint_sync", "journeymap", "required", "CLIENT"));
        var other = jar("other.jar", "other_mod", dependency("other_mod", "xaeroworldmap", "required", "BOTH"));
        Files.writeString(config().resolve("optional-mods.json"), """
                {"journeymap_waypoint_sync":{"optional":true},"xaeroworldmap":{"requires":["xaerominimap"]}}
                """);
        var all = List.of(journey, minimap, worldMap, mapSync, other);

        var catalog = OptionalMods.load(config(), all);
        assertTrue(catalog.items().isEmpty());
        assertEquals(all, catalog.required(all));
    }

    @Test public void adminPanelStaysInManagedSetWhenPresentEvenIfPolicyMarksItOptional() throws IOException {
        var panel = jar("admin-panel.jar", "minezone_admin_panel", "");
        var all = List.of(panel);
        Files.writeString(config().resolve("optional-mods.json"), """
                {"minezone_admin_panel":{"optional":true}}
                """);

        var catalog = OptionalMods.load(config(), all);
        assertTrue(catalog.items().isEmpty());
        assertEquals(all, catalog.required(all));
    }

    @Test public void appliesConfiguredOptInsTitlesAndExplicitRequiredWithoutFollowingServerDependencies()
            throws IOException {
        var journey = jar("renamed.jar", "journeymap", "");
        var minimap = jar("mini.jar", "xaerominimap", "");
        var markers = jar("markers.jar", "markers_mod", dependency("markers_mod", "journeymap", "required", "SERVER"));
        Files.writeString(config().resolve("optional-mods.json"), """
                {
                  "journeymap":{"optional":false},
                  "xaerominimap":{"title":"Мини-карта"},
                  "markers_mod":{"optional":true,"title":"Метки","requires":["xaerominimap"]}
                }
                """);
        var all = List.of(journey, minimap, markers);

        var catalog = OptionalMods.load(config(), all);
        assertEquals(List.of(journey), catalog.required(all));
        assertEquals(List.of("Мини-карта", "Метки"), catalog.items().stream().map(OptionalMods.Item::title).toList());
        assertEquals(List.of(minimap, markers), catalog.selected(Set.of("markers_mod")));
    }

    @Test public void invalidMetadataPolicyCannotDisableRequiredDownloads() throws IOException {
        var journey = jar("journey.jar", "journeymap", "");
        Files.writeString(config().resolve("optional-mods.json"), """
                {"journeymap":{"optional":"false"}}
                """);

        var catalog = OptionalMods.load(config(), List.of(journey));

        assertTrue(catalog.items().isEmpty());
        assertEquals(List.of(journey), catalog.required(List.of(journey)));
    }

    @Test public void codecRejectsInvalidLengthTrailingDataAndUnlistedDependencies() throws IOException {
        var minimap = jar("mini.jar", "xaerominimap", "");
        var catalog = OptionalMods.load(config(), List.of(minimap));
        byte[] encoded = catalog.encode();
        assertThrows(IOException.class, () -> OptionalMods.decode(Arrays.copyOf(encoded, encoded.length + 1)));
        assertThrows(IOException.class, () -> OptionalMods.decode(Arrays.copyOf(encoded, encoded.length - 1)));
        assertThrows(IOException.class, () -> OptionalMods.decode(new byte[OptionalMods.MAX_BYTES + 1]));
        assertThrows(IllegalArgumentException.class, () -> new OptionalMods(List.of(
                new OptionalMods.Item("xaerominimap", "Minimap", minimap, List.of("absent")))));
    }

    @Test public void remembersDeclinesAcrossVersionsAndPromptsOnlyForNewChoices() throws IOException {
        var file = config().resolve("profile/choices.properties");
        var first = jar("journey-1.jar", "journeymap", "");
        var catalog = OptionalMods.load(config(), List.of(first));
        var fresh = ModChoices.read(file, catalog, id -> true);
        assertTrue(fresh.prompt());
        assertEquals(Set.of("journeymap"), fresh.selected());
        new ModChoices(catalog, Set.of(), false).save(file);
        var newer = jar("journey-2.jar", "journeymap", "");
        var updated = OptionalMods.load(config(), List.of(newer));
        var saved = ModChoices.read(file, updated, id -> true);
        assertTrue(!saved.prompt());
        assertTrue(saved.managed(List.of()).isEmpty());
        var world = jar("world.jar", "xaeroworldmap", "");
        var expanded = OptionalMods.load(config(), List.of(newer, world));
        var added = ModChoices.read(file, expanded, id -> true);
        assertTrue(added.prompt());
        assertEquals(Set.of("xaeroworldmap"), added.selected());
        added.save(file);
        var required = jar("auth.jar", "minezoneauth", "");
        var managed = added.managed(List.of(required));
        assertEquals(List.of(required, world), managed);
        assertEquals(List.of(0, 2), added.missingMask(List.of(required), List.of(required, newer, world))
                .stream().boxed().toList());
        assertEquals(added.selected(), ModChoices.read(file, expanded, id -> false).selected());
        Files.writeString(config().resolve("optional-mods.json"), """
                {"xaeroworldmap":{"requires":["journeymap"]}}
                """);
        var changed = ModChoices.read(file, OptionalMods.load(config(), List.of(newer, world)), id -> false);
        assertTrue(changed.prompt());
        assertEquals(Set.of("journeymap", "xaeroworldmap"), changed.selected());
    }

    @Test public void oldOptOutNeverAuthorizesRemovalAndOnlyOfferedMapsAreManaged() throws IOException {
        var file = config().resolve("choices.properties");
        Files.writeString(file, "journeymap=false\nxaerominimap=false\nextra_mod=false\n");
        var journey = jar("renamed.jar", "journeymap", "");
        var mini = jar("mini.jar", "xaerominimap", "");
        var extra = jar("extra.jar", "extra_mod", "");
        Files.writeString(config().resolve("optional-mods.json"), """
                {"extra_mod":{"optional":true}}
                """);
        var catalog = OptionalMods.load(config(), List.of(journey, mini, extra));
        var old = ModChoices.read(file, catalog, id -> id.equals("journeymap"));
        assertTrue(old.prompt());
        assertEquals(Set.of("journeymap"), old.selected());
        assertTrue(old.deselectedMaps().isEmpty());
        new ModChoices(catalog, Set.of("xaerominimap"), false).save(file);
        var changed = ModChoices.read(file, catalog, id -> true);
        assertEquals(Set.of("journeymap"), changed.deselectedMaps());
        assertEquals(List.of(mini), changed.managed(List.of()));
        new ModChoices(catalog, Set.of(), false).save(file);
        assertEquals(Set.of("journeymap", "xaerominimap"),
                ModChoices.read(file, catalog, id -> true).deselectedMaps());
    }

    @Test public void combinedLegacyMapSelectionPromptsAgainWithoutAuthorizingRemoval() throws IOException {
        var file = config().resolve("choices.properties");
        Files.writeString(file, """
                minezone.mapSelection.v1=true
                journeymap=true
                xaerominimap=true
                xaeroworldmap=true
                """);
        var journey = jar("journey.jar", "journeymap", "");
        var mini = jar("mini.jar", "xaerominimap", "");
        var world = jar("world.jar", "xaeroworldmap", "");
        var catalog = OptionalMods.load(config(), List.of(journey, mini, world));

        var saved = ModChoices.read(file, catalog, id -> true);

        assertTrue("Existing combined choice must be reviewed", saved.prompt());
        Files.writeString(file, """
                minezone.mapSelection.v1=true
                journeymap=false
                xaerominimap=true
                xaeroworldmap=false
                """);
        var partial = ModChoices.read(file, catalog, id -> false);
        assertTrue(partial.prompt());
        assertTrue(partial.deselectedMaps().isEmpty());
        assertTrue("Do not remove maps before the new choice is saved", saved.deselectedMaps().isEmpty());
    }

    @Test public void savesOnlyJourneyXaeroBundleOrNoMap() throws IOException {
        var file = config().resolve("choices.properties");
        var journey = jar("journey.jar", "journeymap", "");
        var mini = jar("mini.jar", "xaerominimap", "");
        var world = jar("world.jar", "xaeroworldmap", "");
        var catalog = OptionalMods.load(config(), List.of(journey, mini, world));

        assertThrows(IllegalArgumentException.class,
                () -> new ModChoices(catalog, Set.of("journeymap", "xaerominimap", "xaeroworldmap"), false).save(file));
        assertThrows(IllegalArgumentException.class,
                () -> new ModChoices(catalog, Set.of("xaeroworldmap"), false).save(file));

        var xaero = new ModChoices(catalog, Set.of("xaerominimap", "xaeroworldmap"), false);
        xaero.save(file);
        assertEquals(Set.of("xaerominimap", "xaeroworldmap"),
                ModChoices.read(file, catalog, id -> false).selected());

        var journeyOnly = new ModChoices(catalog, Set.of("journeymap"), false);
        journeyOnly.save(file);
        assertEquals(Set.of("journeymap"), ModChoices.read(file, catalog, id -> false).selected());

        new ModChoices(catalog, Set.of(), false).save(file);
        assertTrue(ModChoices.read(file, catalog, id -> true).selected().isEmpty());
    }

    @Test public void xaeroChoiceWorksWhenOnlyMinimapIsOffered() throws IOException {
        var file = config().resolve("choices.properties");
        var mini = jar("mini.jar", "xaerominimap", "");
        var catalog = OptionalMods.load(config(), List.of(mini));
        var choice = new ModChoices(catalog, Set.of("xaerominimap"), false);

        choice.save(file);

        assertEquals(Set.of("xaerominimap"), ModChoices.read(file, catalog, id -> false).selected());
    }

    @Test public void mapAndExtraPreferencesRemainIndependent() throws IOException {
        var file = config().resolve("choices.properties");
        var jm = jar("map.jar", "journeymap", "");
        var mini = jar("mini.jar", "xaerominimap", "");
        var world = jar("world.jar", "xaeroworldmap", "");
        var addon = jar("addon.jar", "jmi", dependency("jmi", "journeymap", "required", "CLIENT"));
        var child = jar("child.jar", "child", dependency("child", "jmi", "required", "CLIENT"));
        var extra = jar("extra.jar", "extra", "");
        Files.writeString(config().resolve("optional-mods.json"),
                "{\"child\":{\"optional\":true},\"extra\":{\"optional\":true}}");
        var maps = OptionalMods.load(config(), List.of(jm, mini, world));
        new ModChoices(maps, Set.of("journeymap"), false).save(file);
        var all = List.of(jm, mini, world, addon, child, extra);
        var catalog = OptionalMods.load(config(), all);
        assertTrue(catalog.required(all).isEmpty());
        var choices = ModChoices.read(file, catalog, Set.of("child", "jmi", "extra")::contains);
        assertTrue(choices.extrasPrompt());
        assertTrue(!choices.mapPrompt());
        assertEquals(Set.of("journeymap"), choices.maps());
        choices.save(file);
        var onlyMaps = ModChoices.readMaps(file, catalog, id -> true);
        assertTrue(!onlyMaps.prompt());
        assertEquals(Set.of("journeymap", "jmi"), onlyMaps.selected());
        assertEquals(Set.of(), onlyMaps.mapBundle(Set.of()));
        var switched = onlyMaps.mapBundle(ModChoices.xaero(catalog));
        assertEquals(Set.of("xaerominimap", "xaeroworldmap"), switched);
        assertThrows(IllegalArgumentException.class, () -> onlyMaps.mapBundle(Set.of("xaerominimap")));
        new ModChoices(catalog, switched, false).saveMaps(file);
        var saved = ModChoices.readMaps(file, catalog, id -> true);
        assertTrue(!saved.prompt());
        assertEquals(switched, saved.selected());
        assertEquals(List.of(mini, world), saved.managed(List.of()));
        assertEquals(Set.of("journeymap"), saved.deselectedMaps());
        assertTrue(Files.readString(file).contains("extra=true"));
        var extrasOnly = OptionalMods.load(config(), List.of(extra));
        var hidden = ModChoices.readMaps(file, extrasOnly, id -> true);
        assertTrue(!hidden.prompt() && hidden.selected().isEmpty());
    }

    private Path config() {
        return root.getRoot().toPath();
    }

    private Pack.Entry jar(String name, String id, String dependencies) throws IOException {
        Path path = Files.createDirectories(config().resolve("client-updates")).resolve(name);
        try (var jar = new ZipOutputStream(Files.newOutputStream(path))) {
            jar.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            jar.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0.0\"\n" + dependencies)
                    .getBytes(StandardCharsets.UTF_8));
        }
        return new Pack.Entry(name, Files.size(path), Pack.hash(path));
    }

    private static String dependency(String id, String mod, String type, String side) {
        return "[[dependencies." + id + "]]\nmodId=\"" + mod + "\"\n"
                + "type=\"" + type + "\"\nside=\"" + side + "\"\n";
    }
}
