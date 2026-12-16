import com.minezone.auth.early.Installer;
import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.ModInventory;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import com.minezone.auth.early.UpdatePeer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class MapAvailabilityMatrixTest {
    private static final String JOURNEY = "journeymap";
    private static final String MINIMAP = "xaerominimap";
    private static final String WORLD_MAP = "xaeroworldmap";
    private static final List<String> MAPS = List.of(JOURNEY, MINIMAP, WORLD_MAP);
    private static final String LIBRARY = "xaerolib";
    private static final String UNRELATED = "privateaddon";
    private static final List<Set<String>> MAP_SETS = List.of(
            Set.of(), Set.of(JOURNEY), Set.of(MINIMAP), Set.of(WORLD_MAP),
            Set.of(JOURNEY, MINIMAP), Set.of(JOURNEY, WORLD_MAP), Set.of(MINIMAP, WORLD_MAP), Set.copyOf(MAPS));

    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void firstJoinAndSavedChoicesFollowAvailabilityAndLocalInventory() throws Exception {
        for (Set<String> offered : MAP_SETS) {
            var server = catalog(offered);
            Set<String> xaero = intersection(offered, Set.of(MINIMAP, WORLD_MAP));
            assertEquals(offered, server.catalog().items().stream().map(OptionalMods.Item::id).collect(Collectors.toSet()));
            assertEquals(xaero, ModChoices.xaero(server.catalog()));

            for (Set<String> installed : MAP_SETS) {
                var profile = profile(server, installed);
                var fresh = ModChoices.read(profile.preferences(), server.catalog(), installed::contains);
                String state = "offered=" + offered + ", installed=" + installed;

                assertEquals(state, !offered.isEmpty(), fresh.prompt());
                assertEquals(state, intersection(offered, installed), fresh.selected());
                assertTrue(state, fresh.deselectedMaps().isEmpty());
                assertFalse(state, Files.exists(profile.preferences()));

                var alternatives = new ArrayList<Set<String>>();
                alternatives.add(Set.of());
                if (offered.contains(JOURNEY)) alternatives.add(Set.of(JOURNEY));
                if (!xaero.isEmpty()) alternatives.add(xaero);

                for (Set<String> enabled : alternatives) {
                    var choices = new ModChoices(server.catalog(), enabled, false);
                    choices.save(profile.preferences());
                    var saved = ModChoices.read(profile.preferences(), server.catalog(), installed::contains);
                    String choice = state + ", saved=" + enabled;

                    assertFalse(choice, saved.prompt());
                    assertEquals(choice, enabled, saved.selected());
                    var manifest = saved.managed(server.required());
                    var expectedManifest = new HashSet<>(names(enabled));
                    expectedManifest.add(name(LIBRARY));
                    assertEquals(choice, expectedManifest, manifest.stream().map(Pack.Entry::name).collect(Collectors.toSet()));
                    assertEquals(choice, names(difference(enabled, installed)), UpdatePeer.missing(profile.mods(), Pack.encode(manifest))
                            .stream().map(Pack.Entry::name).collect(Collectors.toSet()));
                    assertEquals(choice, names(difference(intersection(offered, installed), enabled)), ModInventory.mapRemovals(
                            profile.mods(), saved.deselectedMaps()).stream().map(Pack.Backup::name).collect(Collectors.toSet()));
                }

                if (offered.contains(JOURNEY) && !xaero.isEmpty()) {
                    assertThrows(IllegalArgumentException.class,
                            () -> new ModChoices(server.catalog(), offered, false).save(profile.preferences()));
                }
                if (xaero.size() == 2) {
                    assertThrows(IllegalArgumentException.class,
                            () -> new ModChoices(server.catalog(), Set.of(MINIMAP), false).save(profile.preferences()));
                }
            }
        }
    }

    @Test public void decliningMapsArchivesOnlyOfferedMapsAndPreservesPlayerData() throws Exception {
        for (Set<String> offered : MAP_SETS) {
            var server = catalog(offered);
            var profile = profile(server, ModChoices.MAP_IDS);
            Path waypoints = profile.mods().getParent().resolve("journeymap/waypoints/test.json");
            Files.createDirectories(waypoints.getParent());
            Files.writeString(waypoints, "test waypoint");

            new ModChoices(server.catalog(), Set.of(), false).save(profile.preferences());
            var saved = ModChoices.read(profile.preferences(), server.catalog(), ModChoices.MAP_IDS::contains);
            var removals = ModInventory.mapRemovals(profile.mods(), saved.deselectedMaps());
            var previousHashes = new java.util.HashMap<String, String>();
            for (String id : ModChoices.MAP_IDS) previousHashes.put(id, Pack.hash(profile.mods().resolve(name(id))));
            String libraryHash = Pack.hash(profile.mods().resolve(name(LIBRARY)));
            String unrelatedHash = Pack.hash(profile.mods().resolve(name(UNRELATED)));

            if (!removals.isEmpty()) {
                Path stage = Installer.stage(profile.mods(), null, saved.managed(server.required()), List.of(),
                        bytes -> fail("No download expected when declining maps"), removals);
                for (String id : MAPS) assertTrue(Files.isRegularFile(profile.mods().resolve(name(id))));
                Installer.apply(profile.mods(), stage);
                for (String id : offered) {
                    assertFalse(Files.exists(profile.mods().resolve(name(id))));
                    assertEquals(previousHashes.get(id), Pack.hash(stage.resolve("backup").resolve(name(id))));
                }
            }

            for (String id : difference(ModChoices.MAP_IDS, offered))
                assertEquals(previousHashes.get(id), Pack.hash(profile.mods().resolve(name(id))));
            assertEquals(libraryHash, Pack.hash(profile.mods().resolve(name(LIBRARY))));
            assertEquals(unrelatedHash, Pack.hash(profile.mods().resolve(name(UNRELATED))));
            assertEquals("test waypoint", Files.readString(waypoints));
        }
    }

    @Test public void aMissingOfferDoesNotEraseSavedChoiceAndAnAddedMapRequiresConfirmation() throws Exception {
        var complete = catalog(ModChoices.MAP_IDS);
        var profile = profile(complete, Set.of(MINIMAP, WORLD_MAP));
        Set<String> xaero = Set.of(MINIMAP, WORLD_MAP);
        new ModChoices(complete.catalog(), xaero, false).save(profile.preferences());
        byte[] before = Files.readAllBytes(profile.preferences());

        for (Set<String> offered : MAP_SETS) {
            var reduced = catalog(offered);
            var reread = ModChoices.read(profile.preferences(), reduced.catalog(), xaero::contains);
            assertFalse("offered=" + offered, reread.prompt());
            assertEquals("offered=" + offered, intersection(offered, xaero), reread.selected());
            assertTrue("offered=" + offered, ModInventory.mapRemovals(profile.mods(), reread.deselectedMaps()).isEmpty());
            assertArrayEquals(before, Files.readAllBytes(profile.preferences()));
        }
        assertEquals(xaero, ModChoices.read(profile.preferences(), complete.catalog(), xaero::contains).selected());

        for (Set<String> previouslyOffered : MAP_SETS) {
            if (previouslyOffered.equals(ModChoices.MAP_IDS)) continue;
            var earlier = catalog(previouslyOffered);
            new ModChoices(earlier.catalog(), Set.of(), false).save(profile.preferences());
            var expanded = ModChoices.read(profile.preferences(), complete.catalog(), xaero::contains);
            assertTrue("before=" + previouslyOffered, expanded.prompt());
            assertTrue("before=" + previouslyOffered, expanded.deselectedMaps().isEmpty());
        }
    }

    private record ServerCatalog(Path files, OptionalMods catalog, List<Pack.Entry> required) {}
    private record Profile(Path mods, Path preferences) {}

    private ServerCatalog catalog(Set<String> offered) throws IOException {
        Path config = root.newFolder().toPath();
        Path files = Files.createDirectory(config.resolve("client-updates"));
        List<Pack.Entry> entries = new ArrayList<>();
        entries.add(entry(jar(files, LIBRARY)));
        for (String id : MAPS) {
            if (offered.contains(id)) entries.add(entry(jar(files, id)));
        }
        var catalog = OptionalMods.load(config, entries);
        return new ServerCatalog(files, OptionalMods.decode(catalog.encode()), catalog.required(entries));
    }

    private Profile profile(ServerCatalog server, Set<String> installed) throws IOException {
        Path directory = root.newFolder().toPath();
        Path mods = Files.createDirectory(directory.resolve("mods"));
        Files.copy(server.files().resolve(name(LIBRARY)), mods.resolve(name(LIBRARY)));
        jar(mods, UNRELATED);
        for (String id : installed) {
            Path available = server.files().resolve(name(id));
            if (Files.exists(available)) Files.copy(available, mods.resolve(name(id)));
            else jar(mods, id);
        }
        return new Profile(mods, directory.resolve("config/choices.properties"));
    }

    private static Path jar(Path directory, String id) throws IOException {
        Path target = directory.resolve(name(id));
        try (var zip = new ZipOutputStream(Files.newOutputStream(target))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            String metadata = "[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0.0\"\n";
            if (id.equals(MINIMAP) || id.equals(WORLD_MAP)) metadata += "[[dependencies." + id
                    + "]]\nmodId=\"xaerolib\"\ntype=\"required\"\nside=\"BOTH\"\n";
            zip.write(metadata.getBytes(StandardCharsets.UTF_8));
        }
        return target;
    }

    private static Pack.Entry entry(Path path) throws IOException {
        return new Pack.Entry(path.getFileName().toString(), Files.size(path), Pack.hash(path));
    }

    private static String name(String id) { return id + ".jar"; }

    private static Set<String> names(Set<String> ids) {
        return ids.stream().map(MapAvailabilityMatrixTest::name).collect(Collectors.toSet());
    }

    private static Set<String> intersection(Set<String> left, Set<String> right) {
        var result = new HashSet<>(left);
        result.retainAll(right);
        return result;
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        var result = new HashSet<>(left);
        result.removeAll(right);
        return result;
    }
}
