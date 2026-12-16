package com.minezone.auth.early;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

import static org.junit.Assert.*;

public class DownloadJournalTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final byte[] first = {1, 2, 3};
    private final byte[] block = new byte[DownloadJournal.BLOCK];
    private final String name = "Another mod+2029.17.5-beta.11.jar";
    private final String second = "client-0.0.1-dev.jar";

    private Path root() { return temp.getRoot().toPath(); }
    private Path stage() throws IOException { return Files.createTempDirectory(root(), ".minezone-stage-"); }
    private List<Pack.Entry> plan() throws IOException {
        return List.of(new Pack.Entry(name, first.length, Pack.hashStream(new ByteArrayInputStream(first))),
                new Pack.Entry(second, block.length + 20, "a".repeat(64)));
    }

    private Path partial() throws IOException {
        Path dir = stage();
        try (var journal = DownloadJournal.start(dir, plan())) {
            journal.record(first, first.length);
            Files.write(dir.resolve(name), first);
            journal.record(block, block.length);
            Files.write(dir.resolve(second + ".part"), block);
        }
        return dir;
    }

    @Test public void allDownloadBoundariesAndRetriesAreIndependentOfVersions() throws Exception {
        for (int step = 0; step <= 5; step++) {
            Path dir = stage();
            try (var journal = DownloadJournal.start(dir, plan())) {
                if (step > 0) Files.createFile(dir.resolve(name + ".part"));
                if (step > 1) {
                    journal.record(first, first.length);
                    Files.write(dir.resolve(name + ".part"), first);
                }
                if (step > 2) Files.move(dir.resolve(name + ".part"), dir.resolve(name));
                if (step > 3) Files.createFile(dir.resolve(second + ".part"));
                if (step > 4) {
                    journal.record(block, block.length);
                    Files.write(dir.resolve(second + ".part"), block);
                }
                BackupRetention.maintain(root());
                assertTrue(Files.isDirectory(dir));
            }
            BackupRetention.maintain(root());
            BackupRetention.maintain(root());
            assertFalse("step " + step, Files.exists(dir));
        }
    }

    @Test public void everyVerifiedDownloadCanBeReplacedByDifferentVersions() throws Exception {
        for (String version : List.of("1.3.5", "1.13.1-prerelease.3", "42.10.7", "future+nightly")) {
            Path dir = stage();
            String jar = "another-project-" + version + ".jar";
            var entry = new Pack.Entry(jar, 3, Pack.hashStream(new ByteArrayInputStream(first)));
            try (var journal = DownloadJournal.start(dir, List.of(entry))) {
                journal.record(first, first.length);
                Files.write(dir.resolve(jar), first);
            }
            BackupRetention.maintain(root());
            assertFalse(version, Files.exists(dir));
        }
    }

    @Test public void unrelatedActivePlanCannotBeErasedByFailureCleanup() throws Exception {
        Path dir = partial();
        var note = Files.writeString(dir.resolve("move"), "not from this operation");
        DownloadJournal.recover(dir);
        assertEquals("not from this operation", Files.readString(note));
        assertArrayEquals(first, Files.readAllBytes(dir.resolve(name)));
    }

    @Test public void cleanupCanResumeInReverseOrderAndNeverRotatesBackups() throws Exception {
        Path dir = partial();
        Files.delete(dir.resolve(second + ".part"));
        Path saved = Files.createDirectories(stage().resolve("backup")).resolve("player.jar");
        Files.write(saved, first);
        BackupRetention.maintain(root());
        assertFalse(Files.exists(dir));
        assertArrayEquals(first, Files.readAllBytes(saved));
    }

    @Test public void alteredBlocksAndFullDownloadsArePreservedAsASet() throws Exception {
        Path a = partial(), b = partial(), c = partial();
        Files.write(a.resolve(name), new byte[]{7,8,9});
        var altered = block.clone();
        altered[1000]++;
        Files.write(b.resolve(second + ".part"), altered);
        Files.write(c.resolve(second + ".part"), new byte[]{1});
        BackupRetention.maintain(root());
        for (var dir : List.of(a,b,c)) {
            assertTrue(Files.exists(dir.resolve(name)));
            assertTrue(Files.exists(dir.resolve(second + ".part")));
            assertTrue(Files.exists(dir.resolve(DownloadJournal.NAME)));
        }
    }

    @Test public void markerMustMatchDirectoryPlanAndContents() throws Exception {
        Path changed = partial(), moved = partial(), missing = partial(), broken = partial();
        Path marker = changed.resolve(DownloadJournal.NAME);
        byte[] bytes = Files.readAllBytes(marker);
        bytes[bytes.length - 2 * 32 - 1] ^= 1;
        Files.write(marker, bytes);
        Files.move(moved.resolve(DownloadJournal.NAME), missing.resolve(DownloadJournal.NAME),
                StandardCopyOption.REPLACE_EXISTING);
        Files.write(broken.resolve(DownloadJournal.NAME), new byte[]{1,2});
        Path good = partial();
        BackupRetention.maintain(root());
        for (var dir : List.of(changed, moved, missing, broken)) assertTrue(Files.exists(dir.resolve(name)));
        assertFalse(Files.exists(good));
    }

    @Test public void foreignDataPlansAndInstallationsAreOffLimits() throws Exception {
        for (String extra : List.of("backup", "backup.complete", "installer.ready", "index", "keep", "move",
                "remove", "install.log", "notes.txt", "foreign.jar", "other.part")) {
            Path dir = partial();
            if (extra.equals("backup")) Files.createDirectory(dir.resolve(extra));
            else Files.writeString(dir.resolve(extra), "foreign");
            BackupRetention.maintain(root());
            assertTrue(extra, Files.exists(dir.resolve(extra)));
            assertTrue(extra, Files.exists(dir.resolve(name)));
        }
    }

    @Test public void symlinksHardLinksAndLockedDownloadsAreNeverFollowed() throws Exception {
        Path a = partial(), b = partial(), c = partial(), busy = partial();
        Path outside = Files.write(root().resolve("outside"), first);
        Files.delete(a.resolve(name));
        Files.createSymbolicLink(a.resolve(name), outside);
        Files.createLink(root().resolve("link"), b.resolve(name));
        Path marker = c.resolve(DownloadJournal.NAME);
        Files.createSymbolicLink(marker, Files.move(marker, root().resolve("outside-marker")));
        try (var ch = FileChannel.open(busy.resolve(second + ".part"), StandardOpenOption.WRITE);
             var lock = ch.lock()) {
            BackupRetention.maintain(root());
            for (var dir : List.of(a,c,busy)) assertTrue(Files.exists(dir.resolve(name)));
            if (root().getFileSystem().supportedFileAttributeViews().contains("unix"))
                assertTrue(Files.exists(b.resolve(name)));
        }
        BackupRetention.maintain(root());
        assertFalse(Files.exists(busy));
        assertArrayEquals(first, Files.readAllBytes(outside));
    }
}
