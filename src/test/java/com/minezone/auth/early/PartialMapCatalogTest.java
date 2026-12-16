package com.minezone.auth.early;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.nio.file.Files;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.Assert.*;

public class PartialMapCatalogTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void missingJourneyMapExcludesJmiFromBothIndexesAndKeepsOriginal() throws Exception {
        var config = root.getRoot().toPath();
        var dir = Files.createDirectory(config.resolve("client-updates"));
        var addon = dir.resolve("renamed.jar");
        try (var out = new ZipOutputStream(Files.newOutputStream(addon))) {
            out.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            out.write("""
                    [[mods]]
                    modId="jmi"
                    [[dependencies.jmi]]
                    modId="journeymap"
                    type="required"
                    side="CLIENT"
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        try (var catalog = new UpdateCatalog(config, List.of("renamed.jar"), ignored -> {})) {
            var active = catalog.current();
            assertTrue(Pack.decode(active.index()).isEmpty());
            assertNull(active.optional());
            assertTrue(active.names().isEmpty());
            assertTrue(active.objects().isEmpty());
            assertTrue(Files.exists(addon));
        }
    }
}
