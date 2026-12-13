import com.minezone.auth.early.Pack;
import com.minezone.auth.early.Installer;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.nio.file.Files;
import java.io.IOException;
import java.util.List;
import static org.junit.Assert.*;

public class PackTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void rejectsDuplicateEntriesAndPaths() throws Exception {
        var file = new Pack.Entry("minezoneauth-1.4.0.jar", 7, "a".repeat(64));
        assertEquals(List.of(file), Pack.decode(Pack.encode(List.of(file))));
        assertThrows(IOException.class, () -> Pack.encode(List.of(file, file)));
        assertFalse(Pack.safe("../outside.jar"));
        assertFalse(Pack.safe("CON.jar"));
    }

    @Test public void rejectsCorruptionBeforeMovingOldFiles() throws Exception {
        var mods = temp.newFolder("mods").toPath();
        var stage = temp.newFolder("stage").toPath();
        var old = Files.writeString(mods.resolve("minezoneauth-1.3.5.jar"), "old");
        var entry = new Pack.Entry("minezoneauth-1.4.0.jar", 3, "0".repeat(64));
        Files.writeString(stage.resolve(entry.name()), "bad");
        Files.write(stage.resolve("index"), Pack.encode(List.of(entry)));
        assertThrows(IOException.class, () -> Installer.apply(mods, stage));
        assertEquals("old", Files.readString(old));
        assertFalse(Files.exists(mods.resolve(entry.name())));
    }
}
