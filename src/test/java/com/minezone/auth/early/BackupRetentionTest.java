package com.minezone.auth.early;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class BackupRetentionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final String PARTIAL = "minezoneauth-1.8.0-prerelease.1.jar";
    private static final FileTime OLD = FileTime.fromMillis(1_600_000_000_000L);

    private Path interrupted(int id) throws IOException {
        Path dir = Files.createDirectory(temp.getRoot().toPath().resolve(".minezone-stage-" + id));
        Files.writeString(dir.resolve("tab.jar"), "tab");
        Files.writeString(dir.resolve("sync.jar"), "sync");
        Files.createFile(dir.resolve(PARTIAL));
        age(dir);
        return dir;
    }

    private void age(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            for (Path file : files.toList())
                if (!Files.isSymbolicLink(file)) Files.setLastModifiedTime(file, OLD);
        }
        Files.setLastModifiedTime(dir, OLD);
    }

    private List<Pack.Entry> fingerprints(Path dir) throws IOException {
        return List.of(new Pack.Entry("tab.jar", 3, Pack.hash(dir.resolve("tab.jar"))),
                new Pack.Entry("sync.jar", 4, Pack.hash(dir.resolve("sync.jar"))));
    }

    @Test public void onlyProvenInterruptedDownloadsCanBeRetired() throws Exception {
        Path dir = interrupted(1);
        var known = fingerprints(dir);
        // The production list must reject unrelated JARs even if the empty filename matches.
        BackupRetention.maintain(dir.getParent());
        assertTrue(Files.exists(dir.resolve(PARTIAL)));
        BackupRetention.retireInterrupted(dir, known);
        assertFalse(Files.exists(dir));
    }

    @Test public void activeOrUnrecognizedDownloadsStayInPlace() throws Exception {
        Path busy = interrupted(1);
        var known = fingerprints(busy);
        try (var channel = java.nio.channels.FileChannel.open(busy.resolve(PARTIAL), java.nio.file.StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            BackupRetention.retireInterrupted(busy, known);
            assertTrue(Files.exists(busy.resolve("tab.jar")));
        }
        int id = 10;
        for (String extra : List.of("backup", "backup.complete", "index", "install.log", "installer.ready", "notes.txt")) {
            Path dir = interrupted(id++);
            if (extra.equals("backup")) Files.createDirectory(dir.resolve(extra));
            else Files.writeString(dir.resolve(extra), "keep");
            age(dir);
            BackupRetention.retireInterrupted(dir, known);
            assertTrue(Files.exists(dir.resolve(extra)));
            assertTrue(Files.exists(dir.resolve(PARTIAL)));
        }
        Path changed = interrupted(3), started = interrupted(4), recent = interrupted(5), fresh = interrupted(6);
        Files.writeString(changed.resolve("tab.jar"), "TAB");
        Files.writeString(started.resolve(PARTIAL), "x");
        age(changed);
        age(started);
        Files.setLastModifiedTime(recent.resolve("sync.jar"), FileTime.fromMillis(System.currentTimeMillis()));
        Files.setLastModifiedTime(fresh, FileTime.fromMillis(System.currentTimeMillis()));
        for (var dir : List.of(changed, started, recent, fresh)) {
            BackupRetention.retireInterrupted(dir, known);
            assertTrue(Files.exists(dir.resolve(PARTIAL)));
            assertTrue(Files.exists(dir.resolve("tab.jar")));
        }
    }

    @Test public void retryOnlyRemovesTheVerifiedRemainderOfAnInterruptedCleanup() throws Exception {
        Path root = temp.getRoot().toPath();
        Path logs = Files.createDirectory(root.resolve(".minezone-install-logs"));
        for (int removed = 0; removed < 3; removed++) {
            Path dir = interrupted(10 + removed);
            var known = fingerprints(dir);
            Path pending = Files.move(dir, logs.resolve(dir.getFileName() + ".interrupted"));
            if (removed > 0) Files.delete(pending.resolve(PARTIAL));
            if (removed > 1) Files.delete(pending.resolve("tab.jar"));
            Path extra = Files.writeString(pending.resolve("extra"), "keep");
            BackupRetention.resumeInterrupted(logs, known);
            assertTrue(Files.exists(pending.resolve("sync.jar")));
            Files.delete(extra);
            Files.writeString(pending.resolve("sync.jar"), "SYNC");
            age(pending);
            BackupRetention.resumeInterrupted(logs, known);
            assertTrue(Files.exists(pending.resolve("sync.jar")));
            Files.writeString(pending.resolve("sync.jar"), "sync");
            age(pending);
            BackupRetention.resumeInterrupted(logs, known);
            assertFalse(Files.exists(pending));
        }
    }

    @Test public void interruptedCleanupRejectsLinksAndOccupiedDestination() throws Exception {
        Path dir = interrupted(1);
        var known = fingerprints(dir);
        Path other = interrupted(2);
        Files.delete(other.resolve("tab.jar"));
        Files.createSymbolicLink(other.resolve("tab.jar"), dir.resolve("tab.jar"));
        age(other);
        Path link = Files.createSymbolicLink(dir.resolveSibling(".minezone-stage-3"), dir);
        BackupRetention.retireInterrupted(link, known);
        BackupRetention.retireInterrupted(other, known);
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.isSymbolicLink(other.resolve("tab.jar")));
        Path logs = dir.resolveSibling(".minezone-install-logs");
        Files.createSymbolicLink(logs, temp.newFolder().toPath());
        BackupRetention.retireInterrupted(dir, known);
        assertTrue(Files.exists(dir.resolve(PARTIAL)));
        Files.delete(logs);
        Files.createDirectory(logs);
        Path collision = Files.createDirectory(logs.resolve(dir.getFileName() + ".interrupted"));
        BackupRetention.retireInterrupted(dir, known);
        assertTrue(Files.isDirectory(collision));
        assertTrue(Files.exists(dir.resolve(PARTIAL)));
    }

    @Test public void completedUpdatesLeaveFiveStageDirectoriesIncludingAfterCleanInstall() throws Exception {
        Path game = temp.getRoot().toPath();
        for (int i = 1; i <= 9; i++) {
            Path dir = completedStage(game, i, "map.jar");
            installerFiles(dir);
        }
        Path current = Files.createDirectory(game.resolve(".minezone-stage-10"));
        installerFiles(current);
        BackupRetention.completed(current, List.of());
        // The current helper is still using its working directory until the client restarts.
        for (int i = 1; i <= 4; i++) assertFalse(Files.exists(game.resolve(".minezone-stage-" + i)));
        for (int i = 5; i <= 9; i++) assertTrue(Files.exists(game.resolve(".minezone-stage-" + i + "/backup/map.jar")));
        BackupRetention.maintain(game);
        BackupRetention.maintain(game);
        assertFalse(Files.exists(current));
        try (var dirs = Files.newDirectoryStream(game, ".minezone-stage-*")) {
            int count = 0;
            for (var ignored : dirs) count++;
            org.junit.Assert.assertEquals(5, count);
        }
        org.junit.Assert.assertEquals("Minezone update complete\n",
                Files.readString(game.resolve(".minezone-install-logs/.minezone-stage-10.log")));
    }

    @Test public void startupCleansLegacyAndSpentStagesOnlyWithProofAndKnownContents() throws Exception {
        Path game = temp.getRoot().toPath();
        for (int i = 1; i <= 7; i++) {
            Path dir = Files.createDirectory(game.resolve(".minezone-stage-" + i));
            installerFiles(dir);
        }
        Path spent = game.resolve(".minezone-stage-2");
        writeReceipt(spent, List.of(new Pack.Backup("old.jar", 5, "a".repeat(64))));
        Path busy = game.resolve(".minezone-stage-3/install.log");
        Files.writeString(busy, "Installer ready. Waiting for game exit\n");
        Path foreign = Files.writeString(game.resolve(".minezone-stage-4/notes.txt"), "keep");
        Path nested = Files.writeString(game.resolve(".minezone-stage-5/com/minezone/auth/early/Other.class"), "keep");
        Path broken = Files.writeString(game.resolve(".minezone-stage-6/index"), "invalid");
        Path jar = Files.writeString(game.resolve(".minezone-stage-7/extra.jar"), "keep");
        BackupRetention.maintain(game);
        assertFalse(Files.exists(game.resolve(".minezone-stage-1")));
        assertFalse(Files.exists(spent));
        for (Path preserved : List.of(busy, foreign, nested, broken, jar)) assertTrue(Files.exists(preserved));
    }

    @Test public void startupAppliesConfiguredLimitWithoutAnotherDownload() throws Exception {
        Path game = temp.getRoot().toPath();
        Files.writeString(Files.createDirectories(game.resolve("config/minezoneauth"))
                .resolve("installer.properties"), "backupLimit=2");
        for (int i = 1; i <= 6; i++) installerFiles(completedStage(game, i, "map.jar"));
        BackupRetention.maintain(game);
        for (int i = 1; i <= 4; i++) assertFalse(Files.exists(game.resolve(".minezone-stage-" + i)));
        for (int i = 5; i <= 6; i++) assertTrue(Files.exists(game.resolve(".minezone-stage-" + i + "/backup/map.jar")));
    }

    @Test public void legacyEmptyBackupLateCompletionAndPreload() throws Exception {
        Path game = temp.getRoot().toPath();
        Path old = stage(game, 1);
        installerFiles(old);
        Files.delete(old.resolve("installer.ready"));
        Path late = Files.createDirectory(game.resolve(".minezone-stage-2"));
        installerFiles(late);
        Files.writeString(late.resolve("install.log"), "Game exited. Verifying update\n");
        BackupRetention.completed(late, List.of());
        Path preload = Files.createDirectory(game.resolve(".minezone-stage-3"));
        for (String name : List.of("index", "move", "keep")) Files.write(preload.resolve(name), Pack.encode(List.of()));
        BackupRetention.completed(preload, List.of());
        BackupRetention.maintain(game);
        assertFalse(Files.exists(old));
        assertFalse(Files.exists(preload));
        assertTrue(Files.exists(late));
        Files.writeString(late.resolve("install.log"), "Minezone update complete\n");
        BackupRetention.maintain(game);
        assertFalse(Files.exists(late));
    }

    @Test public void retriesInterruptedCleanupButProtectsForeignFiles() throws Exception {
        Path game = temp.getRoot().toPath();
        Path logs = Files.createDirectory(game.resolve(".minezone-install-logs"));
        Path pending = Files.createDirectory(logs.resolve(".minezone-stage-25.retiring"));
        Files.writeString(logs.resolve(".minezone-stage-25.log"), "Minezone update complete\n");
        Files.createFile(game.resolve(".minezone-backups.lock"));
        Files.createFile(pending.resolve("installer.ready"));
        Path other = Files.writeString(pending.resolve("notes.txt"), "keep");
        BackupRetention.maintain(game);
        assertTrue(Files.exists(other));
        Files.delete(other);
        BackupRetention.maintain(game);
        assertFalse(Files.exists(pending));
    }

    @Test public void sameSizeTamperingDoesNotEvictGoodBackup() throws Exception {
        Path game = temp.getRoot().toPath();
        Files.writeString(Files.createDirectories(game.resolve("config/minezoneauth"))
                .resolve("installer.properties"), "backupLimit=1");
        Path valid = completedStage(game, 1, "good.jar");
        Path changed = completedStage(game, 2, "changed.jar");
        Files.writeString(changed.resolve("backup/changed.jar"), "backup-X");
        BackupRetention.maintain(game);
        assertTrue(Files.exists(valid.resolve("backup/good.jar")));
        assertTrue(Files.exists(changed.resolve("backup/changed.jar")));
    }

    private void installerFiles(Path dir) throws IOException {
        Files.write(dir.resolve("index"), Pack.encode(List.of()));
        Files.write(dir.resolve("keep"), Pack.encode(List.of()));
        Files.write(dir.resolve("move"), Files.exists(dir.resolve("backup.complete"))
                ? Files.readAllBytes(dir.resolve("backup.complete")) : Pack.encodeBackups(List.of()));
        Files.createFile(dir.resolve("installer.ready"));
        Files.writeString(dir.resolve("install.log"), "Minezone update complete\n");
        Path classes = Files.createDirectories(dir.resolve("com/minezone/auth/early"));
        Files.writeString(classes.resolve("Installer.class"), "fixture");
        Files.writeString(dir.resolve("minezone-core.bin"), "fixture");
    }

    @Test public void defaultKeepsFiveNewestCompletedBackupsAndIgnoresEmptyStages() throws Exception {
        Path game = temp.getRoot().toPath();
        var stages = new java.util.ArrayList<Path>();
        for (int i = 1; i <= 7; i++) stages.add(completedStage(game, i, "old-" + i + ".jar"));
        Path empty = stage(game, 8);
        Path newest = stage(game, 9);
        byte[] outside = bytes("outside");
        Path unrelated = Files.write(game.resolve("unrelated.jar"), outside);

        BackupRetention.completed(newest, List.of(backup(newest, "new.jar", bytes("new"))));

        for (int i = 0; i < 3; i++) {
            assertTrue(Files.isDirectory(stages.get(i)));
            assertFalse(Files.exists(stages.get(i).resolve("backup")));
        }
        for (int i = 3; i < stages.size(); i++) assertTrue(Files.exists(stages.get(i).resolve("backup")));
        assertTrue(Files.exists(newest.resolve("backup/new.jar")));
        assertTrue(Files.isDirectory(empty.resolve("backup")));
        assertTrue(Files.exists(unrelated));
        assertTrue(java.util.Arrays.equals(outside, Files.readAllBytes(unrelated)));
    }

    @Test public void customPositiveLimitIsHonoredAndInvalidLimitFallsBackToFive() throws Exception {
        Path game = temp.getRoot().toPath();
        Path config = Files.createDirectories(game.resolve("config/minezoneauth"));
        Files.writeString(config.resolve("installer.properties"), "backupLimit=2\n");
        var stages = new java.util.ArrayList<Path>();
        for (int i = 1; i <= 4; i++) stages.add(completedStage(game, i, "old-" + i + ".jar"));
        Path newest = stage(game, 5);

        BackupRetention.completed(newest, List.of(backup(newest, "new.jar", bytes("new"))));

        for (int i = 0; i < 3; i++) {
            assertTrue(Files.isDirectory(stages.get(i)));
            assertFalse(Files.exists(stages.get(i).resolve("backup")));
        }
        assertTrue(Files.exists(stages.get(3).resolve("backup")));
        assertTrue(Files.exists(newest.resolve("backup/new.jar")));

        Path fallbackGame = Files.createDirectory(game.resolve("fallback"));
        Path fallbackConfig = Files.createDirectories(fallbackGame.resolve("config/minezoneauth"));
        Files.writeString(fallbackConfig.resolve("installer.properties"), "backupLimit=not-a-number\n");
        for (int i = 1; i <= 6; i++) completedStage(fallbackGame, i, "keep-" + i + ".jar");
        Path fallback = stage(fallbackGame, 7);
        BackupRetention.completed(fallback, List.of(backup(fallback, "latest.jar", bytes("latest"))));
        for (int i = 1; i <= 2; i++) assertFalse(Files.exists(fallbackGame.resolve(".minezone-stage-" + i + "/backup")));
        for (int i = 3; i <= 6; i++) assertTrue(Files.exists(fallbackGame.resolve(".minezone-stage-" + i + "/backup")));
        assertTrue(Files.exists(fallback.resolve("backup/latest.jar")));
    }

    @Test public void alteredUnknownOrSymlinkEntriesMakeAnOldBackupIneligible() throws Exception {
        Path game = temp.getRoot().toPath();
        Path config = Files.createDirectories(game.resolve("config/minezoneauth"));
        Files.writeString(config.resolve("installer.properties"), "backupLimit=1\n");
        Path modified = completedStage(game, 1, "modified.jar");
        Files.writeString(modified.resolve("backup/modified.jar"), "modified");
        Path unknown = completedStage(game, 2, "known.jar");
        Files.writeString(unknown.resolve("backup/foreign.jar"), "foreign");
        Path symlink = stage(game, 3);
        Path target = Files.writeString(game.resolve("outside.jar"), "outside-target");
        Path link = symlink.resolve("backup/linked.jar");
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unsupported) {
            org.junit.Assume.assumeNoException(unsupported);
        }
        var symlinkEntry = new Pack.Backup("linked.jar", Files.size(target), Pack.hash(target));
        writeReceipt(symlink, List.of(symlinkEntry));

        Path control = completedStage(game, 4, "eligible.jar");
        Path current = stage(game, 5);
        BackupRetention.completed(current, List.of(backup(current, "current.jar", bytes("current"))));

        assertTrue(Files.isDirectory(control));
        assertFalse(Files.exists(control.resolve("backup")));
        assertTrue(Files.exists(modified.resolve("backup/modified.jar")));
        assertTrue(Files.exists(unknown.resolve("backup/known.jar")));
        assertTrue(Files.exists(unknown.resolve("backup/foreign.jar")));
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.exists(target));
        assertTrue(Files.exists(current.resolve("backup/current.jar")));
    }

    @Test public void resumesOnlyKnownFilesOfPartiallyExpiredBackup() throws Exception {
        Path game = temp.getRoot().toPath();
        var old = stage(game, 1);
        var first = backup(old, "first.jar", bytes("first"));
        var second = backup(old, "second.jar", bytes("second"));
        writeReceipt(old, List.of(first, second));
        var pending = Files.move(old.resolve("backup"), old.resolve("backup.expiring"));
        Files.delete(pending.resolve("first.jar"));
        var foreign = Files.writeString(pending.resolve("notes.txt"), "keep");
        Path current = stage(game, 2);
        BackupRetention.completed(current, List.of(backup(current, "new.jar", bytes("new"))));
        assertTrue(Files.isRegularFile(pending.resolve("second.jar")));
        assertTrue(Files.isRegularFile(foreign));
        Files.delete(foreign);
        Path next = stage(game, 3);
        BackupRetention.completed(next, List.of(backup(next, "last.jar", bytes("last"))));
        assertFalse(Files.exists(pending));
        assertTrue(Files.exists(current.resolve("backup/new.jar")));
    }

    @Test public void legacyBackupsNeedSuccessfulInstallAndExactPlan() throws Exception {
        var game = temp.getRoot().toPath();
        Files.writeString(Files.createDirectories(game.resolve("config/minezoneauth"))
                .resolve("installer.properties"), "backupLimit=1");
        for (int i = 1; i <= 2; i++) {
            var old = stage(game, i);
            Files.createDirectories(old.resolve("com/minezone/auth/early"));
            Files.createFile(old.resolve("com/minezone/auth/early/Installer.class"));
            Files.write(old.resolve("index"), Pack.encode(List.of()));
            Files.write(old.resolve("keep"), Pack.encode(List.of()));
            Files.write(old.resolve("move"), Pack.encodeBackups(List.of(backup(old, "map.jar", bytes("map")))));
            Files.writeString(old.resolve("install.log"), i == 1 ? "Minezone update complete\n" : "Update failed");
        }
        var current = stage(game, 3);
        BackupRetention.completed(current, List.of(backup(current, "new.jar", bytes("new"))));
        assertFalse(Files.exists(game.resolve(".minezone-stage-1/backup")));
        assertTrue(Files.exists(game.resolve(".minezone-stage-2/backup/map.jar")));
    }

    private Path completedStage(Path game, int id, String jarName) throws IOException {
        Path stage = stage(game, id);
        var entry = backup(stage, jarName, bytes("backup-" + id));
        writeReceipt(stage, List.of(entry));
        Files.setLastModifiedTime(stage.resolve("backup.complete"), FileTime.fromMillis(id * 1000L));
        return stage;
    }

    private Path stage(Path game, int id) throws IOException {
        Path stage = Files.createDirectory(game.resolve(".minezone-stage-" + id));
        Files.createDirectory(stage.resolve("backup"));
        return stage;
    }

    private Pack.Backup backup(Path stage, String name, byte[] contents) throws IOException {
        Path file = Files.write(stage.resolve("backup").resolve(name), contents);
        return new Pack.Backup(name, contents.length, Pack.hash(file));
    }

    private void writeReceipt(Path stage, List<Pack.Backup> entries) throws IOException {
        Files.write(stage.resolve("backup.complete"), Pack.encodeBackups(entries));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
