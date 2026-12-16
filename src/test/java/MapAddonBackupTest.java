import com.minezone.auth.early.Installer;
import com.minezone.auth.early.ModInventory;
import com.minezone.auth.early.Pack;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class MapAddonBackupTest {
    private static final Set<String> NO_JOURNEYMAP = Set.of("journeymap");
    private static final String JMI_DEPENDENCY = """
            [[dependencies.jmi]]
            modId="journeymap"
            type="required"
            side="CLIENT"
            """;

    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void backsUpJourneyMapAndItsInstalledAddonTogether() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var map = jar(mods, "renamed-map.jar", "", "journeymap");
        var jmi = jar(mods, "renamed-addon.jar", JMI_DEPENDENCY, "jmi");
        var misleading = backupOf(jar(mods, "jmi-other.jar", "", "privateaddon"));
        var settings = Files.writeString(root.newFolder("config").toPath().resolve("jmi.toml"), "settings");

        var removals = ModInventory.mapRemovals(mods, NO_JOURNEYMAP);
        assertEquals(Set.of(backupOf(map), backupOf(jmi)), Set.copyOf(removals));
        var stage = stage(mods, List.of(), removals);
        Installer.apply(mods, stage);

        assertFalse(Files.exists(map));
        assertFalse(Files.exists(jmi));
        assertEquals(misleading, backupOf(mods.resolve(misleading.name())));
        for (var removal : removals) {
            assertEquals(removal, backupOf(stage.resolve("backup").resolve(removal.name())));
        }
        assertEquals("settings", Files.readString(settings));
        assertTrue(ModInventory.mapRemovals(mods, NO_JOURNEYMAP).isEmpty());
    }

    @Test public void onlyStandaloneJmiWithMandatoryClientDependencyFollowsJourneyMap() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var map = jar(mods, "journeymap.jar", "", "journeymap");
        jar(mods, "optional-dependency.jar", JMI_DEPENDENCY.replace("required", "optional"), "jmi");
        jar(mods, "serverside-dependency.jar", JMI_DEPENDENCY.replace("CLIENT", "SERVER"), "jmi");
        jar(mods, "another-mods-dependency.jar", JMI_DEPENDENCY.replace("dependencies.jmi",
                "dependencies.privateaddon"), "jmi");
        jar(mods, "mixed.jar", JMI_DEPENDENCY, "jmi", "privateaddon");
        jar(mods, "unrelated.jar", JMI_DEPENDENCY.replace("dependencies.jmi", "dependencies.other"), "other");

        assertEquals(List.of(backupOf(map)), ModInventory.mapRemovals(mods, NO_JOURNEYMAP));
        assertTrue(ModInventory.mapRemovals(mods, Set.of("xaeroworldmap")).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ModInventory.mapRemovals(mods, Set.of("jmi")));
    }

    @Test public void backsUpAnOrphanedJmiWhenJourneyMapIsDeselected() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var jmi = jar(mods, "addon.jar", JMI_DEPENDENCY, "jmi");

        var removals = ModInventory.mapRemovals(mods, NO_JOURNEYMAP);
        assertEquals(List.of(backupOf(jmi)), removals);
        var stage = stage(mods, List.of(), removals);
        Installer.apply(mods, stage);
        assertFalse(Files.exists(jmi));
        assertEquals(removals.getFirst(), backupOf(stage.resolve("backup/addon.jar")));
    }

    @Test public void linkedJmiBlocksRemovalWithoutMovingEitherFile() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var map = jar(mods, "journeymap.jar", "", "journeymap");
        var target = jar(root.getRoot().toPath(), "addon.jar", JMI_DEPENDENCY, "jmi");
        var link = mods.resolve("linked.jar");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) {
            org.junit.Assume.assumeNoException(unsupported);
        }
        assertThrows(ModInventory.RequiredMapException.class, () -> ModInventory.mapRemovals(mods, NO_JOURNEYMAP));
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.exists(map));
        assertTrue(Files.exists(target));
    }

    @Test public void refusesBackupIfJmiIsStillRequired() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var map = jar(mods, "journeymap.jar", "", "journeymap");
        var jmi = jar(mods, "addon.jar", JMI_DEPENDENCY, "jmi");
        var dependent = jar(mods, "dependent.jar",
                JMI_DEPENDENCY.replace("dependencies.jmi", "dependencies.dependent").replace(
                        "modId=\"journeymap\"", "modId=\"jmi\""), "dependent");
        var removals = ModInventory.mapRemovals(mods, NO_JOURNEYMAP);

        var conflict = assertThrows(ModInventory.RequiredMapException.class,
                () -> stage(mods, List.of(), removals));
        assertEquals("jmi", conflict.mapId);
        for (var file : List.of(map, jmi, dependent)) assertTrue(Files.exists(file));
    }

    @Test public void refusesBackupIfManifestKeepsTheJmiJar() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var map = jar(mods, "journeymap.jar", "", "journeymap");
        var jmi = jar(mods, "addon.jar", JMI_DEPENDENCY, "jmi");
        var removals = ModInventory.mapRemovals(mods, NO_JOURNEYMAP);
        var entry = new Pack.Entry("addon.jar", Files.size(jmi), Pack.hash(jmi));

        assertThrows(IOException.class, () -> stage(mods, List.of(entry), removals));
        assertTrue(Files.exists(map));
        assertTrue(Files.exists(jmi));
    }

    @Test public void refusesToChangeProfileIfJmiAppearsAfterStaging() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var map = jar(mods, "journeymap.jar", "", "journeymap");
        var stage = stage(mods, List.of(), ModInventory.mapRemovals(mods, NO_JOURNEYMAP));
        var jmi = jar(mods, "new-addon.jar", JMI_DEPENDENCY, "jmi");

        assertThrows(IOException.class, () -> Installer.apply(mods, stage));
        assertTrue(Files.exists(map));
        assertTrue(Files.exists(jmi));
        assertFalse(Files.exists(stage.resolve("backup")));
    }

    private static Path stage(Path mods, List<Pack.Entry> manifest, List<Pack.Backup> removals) throws Exception {
        return Installer.stage(mods, null, manifest, List.of(), n -> fail("Unexpected download"), removals);
    }

    private static Pack.Backup backupOf(Path file) throws IOException {
        return new Pack.Backup(file.getFileName().toString(), Files.size(file), Pack.hash(file));
    }

    private static Path jar(Path mods, String filename, String dependencies, String... ids) throws IOException {
        var path = mods.resolve(filename);
        var descriptor = new StringBuilder();
        for (var id : ids) {
            descriptor.append("[[mods]]\nmodId=\"").append(id).append("\"\nversion=\"1.0.0\"\n");
        }
        descriptor.append(dependencies);
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(descriptor.toString().getBytes(StandardCharsets.UTF_8));
        }
        return path;
    }
}
