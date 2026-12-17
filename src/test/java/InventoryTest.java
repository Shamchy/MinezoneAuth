import com.minezone.auth.early.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.Assert.*;

public class InventoryTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();
    private Path mods;
    private Path current;
    private List<Pack.Entry> manifest;

    private Path jar(String name, String... ids) throws IOException {
        var path = mods.resolve(name);
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            for (String id : ids) zip.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0.0\"\n").getBytes());
            zip.write("[[dependencies.example]]\nmodId=\"minecraft\"\n".getBytes());
        }
        return path;
    }

    private Pack.Entry snapshot(Path path) throws IOException {
        return new Pack.Entry(path.getFileName().toString(), Files.size(path), Pack.hash(path));
    }

    private Pack.Backup backupOf(Path path) throws IOException {
        return new Pack.Backup(path.getFileName().toString(), Files.size(path), Pack.hash(path));
    }

    @Before public void setup() throws Exception {
        mods = root.newFolder("mods").toPath();
        current = jar("sync-0.6.0.jar", "structurizepacksync");
        manifest = List.of(snapshot(current));
    }

    @Test public void cleanupWithoutDownloadsIsScopedAndIdempotent() throws Exception {
        var other = jar("sync-0.2.0.jar", "privateaddon");
        var multi = jar("multi.jar","structurizepacksync","other");
        var corrupt = Files.writeString(mods.resolve("bad.jar"),"bad");
        var old = jar("renamed.jar","structurizepacksync");
        assertTrue(UpdatePeer.missing(mods,Pack.encode(manifest)).isEmpty());
        assertEquals(List.of(backupOf(old)), ModInventory.backups(mods,manifest,List.of(),null));
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        Installer.apply(mods,stage);
        assertTrue(Files.exists(stage.resolve("backup/renamed.jar")));
        for (var p : List.of(current,other,multi,corrupt)) assertTrue(Files.exists(p));
        assertTrue(ModInventory.backups(mods,manifest,List.of(),null).isEmpty());
    }

    @Test public void cleanupSupportsLocalNamesOutsideTheNetworkFormat() throws Exception {
        var oldCopies = List.of(jar("Копия sync.jar", "structurizepacksync"),
                jar("copy!.jar", "structurizepacksync"), jar("sync-0.5.0.JAR", "structurizepacksync"));
        var other = jar("личный!.JAR", "privateaddon");
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        var expected = new HashSet<Pack.Backup>();
        for (Path old : oldCopies) {
            expected.add(backupOf(old));
            assertFalse(Pack.safe(old.getFileName().toString()));
            assertThrows(IllegalArgumentException.class, () -> snapshot(old));
        }
        assertEquals(expected, new HashSet<>(Pack.decodeBackups(Files.readAllBytes(stage.resolve("move")))));
        Installer.apply(mods,stage);
        for (Path old : oldCopies) {
            assertFalse(Files.exists(old));
            assertTrue(Files.isRegularFile(stage.resolve("backup").resolve(old.getFileName())));
        }
        assertTrue(Files.exists(current));
        assertTrue(Files.exists(other));
    }

    @Test public void caseAliasesAreComparedUsingTheActualFilesystem() throws Exception {
        String upperName = current.getFileName().toString().toUpperCase(Locale.ROOT);
        Path upperPath = mods.resolve(upperName);
        boolean caseInsensitive = Files.exists(upperPath);
        if (!caseInsensitive) jar(upperName, "structurizepacksync");

        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        Installer.apply(mods,stage);
        assertTrue(Files.exists(current));
        assertEquals(!caseInsensitive, Files.exists(stage.resolve("backup").resolve(upperName)));
    }

    @Test public void replacingKeepsTheOriginalSpellingInTheBackup() throws Exception {
        var stage = root.newFolder("stage").toPath();
        Files.copy(current,stage.resolve(current.getFileName()));
        var old = jar("SYNC-OLD.JAR", "structurizepacksync");
        Files.delete(current);
        var upper = Files.move(old,mods.resolve("SYNC-0.6.0.JAR"));
        assertEquals(List.of(backupOf(upper)), ModInventory.backups(mods,manifest,manifest,stage));
    }

    @Test public void localBackupsStillRejectPaths() throws Exception {
        String hash = Pack.hash(current);
        for (String invalid : List.of("../old.jar", "sub/old.jar", "sub\\old.jar", "C:old.jar", "nul.jar")) {
            assertThrows(IllegalArgumentException.class, () -> new Pack.Backup(invalid,1,hash));
        }
    }

    @Test public void aLateDuplicateCannotExpandTheConfirmedBackupPlan() throws Exception {
        var known = jar("known.jar","structurizepacksync");
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        var late = jar("Копия!.JAR","structurizepacksync");
        var other = jar("other.jar","anothermod");
        assertThrows(IOException.class, () -> Installer.apply(mods,stage));
        assertFalse(Files.exists(stage.resolve("backup")));
        for (var path : List.of(current, known, late, other)) assertTrue(Files.isRegularFile(path));

        var retry = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        assertEquals(Set.of(backupOf(known), backupOf(late)),
                new HashSet<>(Pack.decodeBackups(Files.readAllBytes(retry.resolve("move")))));
        Installer.apply(mods,retry);
        assertTrue(Files.exists(retry.resolve("backup/Копия!.JAR")));
        assertTrue(Files.exists(retry.resolve("backup/known.jar")));
        assertTrue(Files.exists(other));
    }

    @Test public void unrelatedLateAdditionsDoNotChangeTheBackupPlan() throws Exception {
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        var other = jar("other.jar","anothermod");
        Installer.apply(mods,stage);
        assertFalse(Files.exists(stage.resolve("backup")));
        assertTrue(Files.exists(other));
    }

    @Test public void newlyOccupiedDestinationStopsInstallation() throws Exception {
        var stage = root.newFolder("stage").toPath();
        Files.move(current,stage.resolve(current.getFileName()));
        Files.write(stage.resolve("index"),Pack.encode(manifest));
        for (String part : List.of("keep","move")) Files.write(stage.resolve(part),Pack.encode(List.of()));
        var added = jar(current.getFileName().toString(),"structurizepacksync");
        assertThrows(IOException.class,()->Installer.apply(mods,stage));
        assertTrue(Files.exists(added));
        assertFalse(Files.exists(stage.resolve("backup")));
    }

    @Test public void rejectsChangedBackupBeforeFirstMove() throws Exception {
        var old = jar("old.jar","structurizepacksync");
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        Files.writeString(old,"changed");
        assertThrows(IOException.class,()->Installer.apply(mods,stage));
        assertTrue(Files.exists(current));
        assertEquals("changed",Files.readString(old));
    }

    @Test public void rejectsChangedCanonicalFile() throws Exception {
        var old = jar("old.jar","structurizepacksync");
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        Files.delete(current);
        assertThrows(IOException.class,()->Installer.apply(mods,stage));
        assertTrue(Files.exists(old));
    }

    @Test public void conflictingTargetsAreNeverOverwritten() throws Exception {
        var stage = root.newFolder("stage").toPath();
        Files.copy(current,stage.resolve(current.getFileName()));
        jar(current.getFileName().toString(),"anothermod");
        assertThrows(IOException.class,()->ModInventory.backups(mods,manifest,manifest,stage));
        assertTrue(Files.exists(current));
    }

    @Test public void ambiguousManifestIsRejected() throws Exception {
        var old = jar("old.jar","structurizepacksync");
        var conflict = List.of(snapshot(current),snapshot(old));
        assertThrows(IOException.class,()->ModInventory.backups(mods,conflict,List.of(),null));
        assertTrue(Files.exists(old));
        assertTrue(Files.exists(current));
    }

    @Test public void removesOnlyApprovedMapJarsWithoutDownloadsOrManifest() throws Exception {
        var journey = jar("renamed.jar", "journeymap");
        var world = jar("worldmap.jar", "xaeroworldmap");
        var minimap = jar("minimap.jar", "xaerominimap");
        var misleading = jar("journeymap.jar", "privateaddon");
        var mixed = jar("mixed.jar", "journeymap", "privateaddon");
        var data = Files.createDirectory(mods.getParent().resolve("journeymap"));
        var ids = Set.of("journeymap", "xaeroworldmap", "xaerominimap");
        var removals = ModInventory.mapRemovals(mods, ids);
        assertEquals(Set.of(backupOf(journey), backupOf(world), backupOf(minimap)), Set.copyOf(removals));
        var stage = Installer.stage(mods,null,List.of(),List.of(),n -> fail(),removals);
        Installer.apply(mods,stage);
        for (var map : List.of(journey,world,minimap)) {
            assertFalse(Files.exists(map));
            assertTrue(Files.exists(stage.resolve("backup").resolve(map.getFileName())));
        }
        for (var kept : List.of(current,misleading,mixed,data)) assertTrue(Files.exists(kept));
        assertEquals(List.of(),ModInventory.mapRemovals(mods,ids));
        assertThrows(IllegalArgumentException.class, () -> ModInventory.mapRemovals(mods,Set.of("privateaddon")));
    }

    @Test public void rejectsUnapprovedCopiesCreatedAfterConfirmation() throws Exception {
        var map = jar("journey.jar", "journeymap");
        var removals = ModInventory.mapRemovals(mods,Set.of("journeymap"));
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail(),removals);
        var late = jar("new.jar", "journeymap");
        assertThrows(IOException.class, () -> Installer.apply(mods,stage));
        assertTrue(Files.exists(map));
        assertTrue(Files.exists(late));
        assertFalse(Files.exists(stage.resolve("backup")));
    }

    @Test public void rejectsRemovalWhenMapRemainsRequiredByAnotherMod() throws Exception {
        var map = jar("journey.jar", "journeymap");
        var removals = ModInventory.mapRemovals(mods,Set.of("journeymap"));
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail(),removals);
        var dependent = mods.resolve("dependent.jar");
        try (var zip = new ZipOutputStream(Files.newOutputStream(dependent))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write("""
                    [[mods]]
                    modId="dependent"
                    version="1.0"
                    [[dependencies.dependent]]
                    modId="journeymap"
                    type="required"
                    side="CLIENT"
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        assertThrows(IOException.class, () -> Installer.apply(mods,stage));
        assertThrows(IOException.class, () -> Installer.stage(mods,null,manifest,List.of(),n -> fail(),removals));
        assertTrue(Files.exists(dependent));
        assertTrue(Files.exists(map));
        assertFalse(Files.exists(stage.resolve("backup")));
    }

    @Test public void rejectsMapRemovalThatConflictsWithRetainedManifest() throws Exception {
        var map = jar("journey.jar", "journeymap");
        var removals = ModInventory.mapRemovals(mods,Set.of("journeymap"));
        assertThrows(IOException.class,
                () -> Installer.stage(mods,null,List.of(snapshot(map)),List.of(),n -> fail(),removals));
        assertTrue(Files.exists(map));
    }
}
