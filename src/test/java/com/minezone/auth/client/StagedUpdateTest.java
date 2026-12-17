package com.minezone.auth.client;

import com.minezone.auth.early.Installer;
import com.minezone.auth.early.ModInventory;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class StagedUpdateTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void aNewBackupRequiresConsentAndCancellationLeavesOriginalsAlone() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var current = jar(mods, "base.jar", "base");
        var keep = List.of(current);
        var preview = BackupPlan.preview(mods, keep, List.of(), new OptionalMods(List.of()));
        assertTrue(preview.isEmpty());
        var other = jar(mods, "renamed.jar", "base");
        var path = Installer.stage(mods, null, keep, List.of(), n -> fail(), List.of());
        var staged = StagedUpdate.read(path, List.of(), keep, List.of());
        assertTrue(staged.needsConsent(preview));
        assertFalse(staged.needsConsent(staged.backups()));
        assertTrue(staged.unchanged(mods, keep, List.of(), List.of()));
        assertFalse(Files.exists(path.resolve("installer.ready")));
        staged.discard();
        assertFalse(Files.exists(path));
        assertEquals(other.hash(), Pack.hash(mods.resolve(other.name())));
        assertEquals(current.hash(), Pack.hash(mods.resolve(current.name())));
    }

    @Test public void changedInventoryAfterStagingBlocksHelperAndForeignFilesPreventCleanup() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var keep = List.of(jar(mods, "base.jar", "base"));
        jar(mods, "alias.jar", "base");
        var path = Installer.stage(mods, null, keep, List.of(), n -> fail(), List.of());
        var staged = StagedUpdate.read(path, List.of(), keep, List.of());
        jar(mods, "later.jar", "base");
        assertFalse(staged.unchanged(mods, keep, List.of(), List.of()));
        var foreign = Files.writeString(path.resolve("extra.txt"), "untouched");
        staged.discard();
        assertEquals("untouched", Files.readString(foreign));
        assertTrue(Files.exists(path.resolve("move")));
        Files.writeString(path.resolve("move"), "broken");
        assertThrows(IOException.class, () -> StagedUpdate.read(path, List.of(), keep, List.of()));
    }

    @Test public void explicitRemovalAndDuplicateAreOnePlanAndChangedContentIsRejected() throws Exception {
        var mods = root.newFolder("mods").toPath();
        var keep = List.of(jar(mods, "base.jar", "base"));
        jar(mods, "copy.jar", "base");
        var extra = jar(mods, "overlays.jar", "moreoverlays");
        var catalog = new OptionalMods(List.of(new OptionalMods.Item("moreoverlays", "Extra", extra, List.of())));
        var removals = ModInventory.optionalRemovals(mods, catalog, Set.of("moreoverlays"));
        var duplicate = BackupPlan.preview(mods, keep, List.of(), catalog);
        var stage = Installer.stage(mods, null, keep, List.of(), n -> fail(), removals);
        var staged = StagedUpdate.read(stage, List.of(), keep, removals);
        assertFalse(staged.needsConsent(List.of(removals.getFirst(), duplicate.getFirst())));
        assertTrue(staged.unchanged(mods, keep, List.of(), removals));
        assertFalse(staged.unchanged(mods, keep, List.of(), List.of()));
        Files.writeString(mods.resolve("base.jar"), "changed");
        assertFalse(staged.unchanged(mods, keep, List.of(), removals));
        assertEquals(extra.hash(), Pack.hash(mods.resolve(extra.name())));
    }

    private static Pack.Entry jar(Path mods, String name, String id) throws IOException {
        var path = mods.resolve(name);
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            out.write(("[[mods]]\nmodId=\"" + id + "\"\nversion=\"1.0.0\"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        return new Pack.Entry(name, Files.size(path), Pack.hash(path));
    }
}
