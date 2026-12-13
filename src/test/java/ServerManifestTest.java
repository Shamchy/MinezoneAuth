import com.minezone.auth.early.ServerManifest;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class ServerManifestTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void oldBatchInstallerFirstGetsOnlyAnUpgraderThatCanRemoveDuplicates() throws IOException {
        var other = jar("minezoneauth-extra-1.7.0.jar", "other_mod", "1.7.0", null);
        var old = jar("minezoneauth-1.3.6.jar", "minezoneauth", "1.3.6", null);
        var auth = jar("minezoneauth-1.7.0-all.jar", "minezoneauth", "1.7.0", null);
        Path dir = auth.getParent();
        var names = select(old, other, auth).stream().map(p -> p.getFileName().toString()).toList();
        assertEquals(auth.getFileName().toString(), ServerManifest.legacyBootstrap(dir, names, true));
        assertEquals(null, ServerManifest.legacyBootstrap(dir, names, false));
        assertEquals(null, ServerManifest.legacyBootstrap(dir,
                List.of(other.getFileName().toString(), old.getFileName().toString()), true));
    }

    @Test public void keepsDistinctIdsWithTheSameFilenamePrefix() throws IOException {
        var map = jar("sync-1.0.jar", "map_sync", "1.0", null);
        var tabs = jar("sync-2.0.jar", "tab_sync", "2.0", null);

        assertEquals(Set.of(map, tabs), Set.copyOf(select(tabs, map)));
    }

    @Test public void usesEmbeddedVersionsAcrossRenamedFiles() throws IOException {
        var old = jar("original-99.0.jar", "map_sync", "1.2.9", null);
        var recent = jar("renamed.jar", "map_sync", "1.2.10", null);

        assertEquals(List.of(recent), select(old, recent));
    }

    @Test public void ranksPrereleaseBuildNumbersAndFinalVersion() throws IOException {
        var early = jar("map-2.0.0-prerelease.2.jar", "map_sync", "2.0.0-prerelease.2", null);
        var late = jar("map-2.0.0-prerelease.10.jar", "map_sync", "2.0.0-prerelease.10", null);
        var stable = jar("map-2.0.0.jar", "map_sync", "2.0.0", null);
        var previousStable = jar("map-1.9.9.jar", "map_sync", "1.9.9", null);

        assertEquals(List.of(late), select(early, late, previousStable));
        assertEquals(List.of(stable), select(late, stable));
    }

    @Test public void resolvesJarVersionPlaceholderAndFallsBackToFilename() throws IOException {
        var old = jar("map-2.0.0-prerelease.2.jar", "map_sync", "${file.jarVersion}", null);
        var recent = jar("mistitled-1.0.0.jar", "map_sync", "${file.jarVersion}", "2.0.0-prerelease.10");

        assertEquals(List.of(recent), select(recent, old));
    }

    @Test public void skipsUnsupportedNamesAndUnreadableJarAndKeepsLibrary() throws IOException {
        var map = jar("map-2.0.0.jar", "map_sync", "2.0.0", null);
        var badName = jar("Копия map-3.0.0.jar", "map_sync", "3.0.0", null);
        var corrupt = Files.writeString(root.getRoot().toPath().resolve("bad.jar"), "broken");
        var library = jar("library.jar", null, null, null);
        var skipped = new ArrayList<Path>();

        assertEquals(Set.of(map, library), Set.copyOf(ServerManifest.select(
                List.of(map, badName, corrupt, library), (file, reason) -> skipped.add(file))));
        assertEquals(Set.of(badName, corrupt), Set.copyOf(skipped));
    }

    private static List<Path> select(Path... paths) {
        return ServerManifest.select(List.of(paths), (file, reason) -> fail(file + " " + reason));
    }

    private Path jar(String file, String id, String version, String implementationVersion)
            throws IOException {
        Path path = root.getRoot().toPath().resolve(file);
        Manifest manifest = new Manifest();
        var attributes = manifest.getMainAttributes();
        attributes.put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (implementationVersion != null) {
            attributes.put(Attributes.Name.IMPLEMENTATION_VERSION, implementationVersion);
        }
        try (var jar = new JarOutputStream(Files.newOutputStream(path), manifest)) {
            if (id != null) {
                jar.putNextEntry(new JarEntry("META-INF/neoforge.mods.toml"));
                String metadata = "[[mods]]\nmodId=\"" + id + "\"\nversion=\"" + version + "\"\n";
                jar.write(metadata.getBytes(StandardCharsets.UTF_8));
            }
        }
        return path;
    }
}
