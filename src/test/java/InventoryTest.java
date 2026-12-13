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
        assertEquals(List.of(snapshot(old)), ModInventory.backups(mods,manifest,List.of(),null));
        var stage = Installer.stage(mods,null,manifest,List.of(),n -> fail());
        Installer.apply(mods,stage);
        assertTrue(Files.exists(stage.resolve("backup/renamed.jar")));
        for (var p : List.of(current,other,multi,corrupt)) assertTrue(Files.exists(p));
        assertTrue(ModInventory.backups(mods,manifest,List.of(),null).isEmpty());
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
}
