package com.minezone.auth.client;

import com.minezone.auth.early.ModInventory;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BackupPlanTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void previewsRenamedRequiredSearchablesAndSameNameOptionalReplacement() throws IOException {
        Path mods = root.newFolder("mods").toPath();
        Path stage = root.newFolder("stage").toPath();
        Path renamed = jar(mods, "mine.jar", "searchables", "1.0.0");
        String name = "Searchables-neoforge-1.21.1-1.0.2.jar";
        Path unrelated = jar(mods, "Searchables-neoforge-1.21.1-1.0.0.jar", "other", "1.0.0");
        Path previous = jar(mods, "Controlling.jar", "controlling", "19.0.6");
        Path extraAlias = jar(mods, "old-controls.jar", "controlling", "19.0.5");
        Pack.Entry searchables = entry(jar(stage, name, "searchables", "1.0.2"));
        Pack.Entry controlling = entry(jar(stage, "Controlling.jar", "controlling", "19.0.7"));
        var catalog = new OptionalMods(List.of(new OptionalMods.Item("controlling", "Controlling", controlling, List.of())));
        var manifest = List.of(searchables, controlling);
        var preview = BackupPlan.preview(mods, manifest, manifest, catalog);

        assertTrue(BackupPlan.same(List.of(backup(renamed), backup(previous), backup(extraAlias)), preview));
        assertTrue(BackupPlan.same(preview, ModInventory.backups(mods, manifest, manifest, stage)));
        assertFalse(preview.contains(backup(unrelated)));
        assertFalse(Files.exists(mods.resolve(name)));
    }

    @Test public void recognizesOptionalSearchablesWithCatalogNameWhilePreservingRetainedDuplicates() throws IOException {
        Path mods = root.newFolder("mods").toPath();
        Path stage = root.newFolder("stage").toPath();
        Path retained = jar(mods, "base.jar", "base", "2");
        Path retainedAlias = jar(mods, "old-base.jar", "base", "1");
        Path dependencyAlias = jar(mods, "mine.jar", "searchables", "1.0.2");
        Pack.Entry dependency = entry(jar(stage, "library.jar", "searchables", "1.0.2"));
        var items = List.of(new OptionalMods.Item("searchables", "Searchables", dependency, List.of()));
        var manifest = List.of(entry(retained), dependency);
        var files = List.of(dependency);

        assertTrue(BackupPlan.same(List.of(backup(retainedAlias), backup(dependencyAlias)),
                BackupPlan.preview(mods, manifest, files, new OptionalMods(items))));
        assertEquals(List.of(backup(retainedAlias)), BackupPlan.preview(mods, List.of(entry(retained)),
                List.of(), new OptionalMods(items)));
    }

    @Test public void discoversUnknownAliasesOnlyInDownloadedPlan() throws IOException {
        Path mods = root.newFolder("mods").toPath();
        Path stage = root.newFolder("stage").toPath();
        Path alias = jar(mods, "old.jar", "unlisted", "1");
        var manifest = List.of(entry(jar(stage, "new.jar", "unlisted", "2")));
        var preview = BackupPlan.preview(mods, manifest, manifest, new OptionalMods(List.of()));
        var actual = ModInventory.backups(mods, manifest, manifest, stage);

        assertTrue(preview.isEmpty());
        assertEquals(List.of(backup(alias)), actual);
        assertFalse(BackupPlan.same(preview, actual));
    }

    @Test public void planComparisonUsesExactSpellingBytesAndUniqueNames() {
        var one = new Pack.Backup("old.jar", 8, "0".repeat(64));
        var two = new Pack.Backup("older.jar", 9, "1".repeat(64));
        assertTrue(BackupPlan.same(List.of(one, two), List.of(two, one)));
        assertFalse(BackupPlan.same(List.of(one), List.of(new Pack.Backup("Old.jar", one.size(), one.hash()))));
        assertFalse(BackupPlan.same(List.of(one), List.of(new Pack.Backup(one.name(), 9, one.hash()))));
        assertFalse(BackupPlan.same(List.of(one), List.of(new Pack.Backup(one.name(), one.size(), two.hash()))));
        assertFalse(BackupPlan.same(List.of(one, one), List.of(one, one)));
        assertFalse(BackupPlan.same(List.of(one, two), List.of(one, one)));
    }

    private static Pack.Entry entry(Path path) throws IOException {
        return new Pack.Entry(path.getFileName().toString(), Files.size(path), Pack.hash(path));
    }

    private static Pack.Backup backup(Path path) throws IOException {
        return new Pack.Backup(path.getFileName().toString(), Files.size(path), Pack.hash(path));
    }

    private static Path jar(Path directory, String name, String id, String version) throws IOException {
        Path path = directory.resolve(name);
        try (var out = new ZipOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            String metadata = "[[mods]]\nmodId = \"" + id + "\"\nversion = \"" + version + "\"\n";
            out.write(metadata.getBytes(StandardCharsets.UTF_8));
        }
        return path;
    }
}
