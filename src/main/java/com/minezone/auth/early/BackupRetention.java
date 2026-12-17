package com.minezone.auth.early;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.FileTime;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Standalone installer code. Only completed, unmodified client JAR backups are eligible. */
public final class BackupRetention {
    private static final int DEFAULT_LIMIT = 5;
    private static final String EXPIRING = "backup.expiring";
    private static final String RECEIPT = "backup.complete";
    private static final String LOGS = ".minezone-install-logs";
    private static final int MAX_PLAN = 4 * 1024 * 1024;
    // A download interrupted before the installer wrote its plan could leave these two complete
    // artifacts (Actions runs 49135526329 and 49140605383) and an empty Auth destination.
    private static final String PARTIAL = "minezoneauth-1.8.0-prerelease.1.jar";
    private static final List<Pack.Entry> LEGACY_DOWNLOADS = List.of(
            new Pack.Entry("custom-tab-compiler-0.8.0-prerelease.1.jar", 2168830,
                    "da1d3fefa3130a7317ef8eb890d88c0c2ec0e27748514a6fc8b4301810ba711d"),
            new Pack.Entry("journeymap-waypoint-sync-0.8.0-prerelease.1.jar", 107505,
                    "ef448064c39903446ceb6d2eae481328045cf422d00519198db2fecdfeb7452b"));

    private BackupRetention() {}

    public static void maintain(Path game) {
        rotate(game.toAbsolutePath().normalize(), null, List.of());
    }

    static void completed(Path stage, List<Pack.Backup> actual) {
        var current = stage.toAbsolutePath().normalize();
        if (ownedStage(current)) rotate(current.getParent(), current, actual);
    }

    private static void rotate(Path root, Path stage, List<Pack.Backup> actual) {
        try {
            if (stage == null && Files.notExists(root.resolve(".minezone-backups.lock"), NOFOLLOW_LINKS)) {
                try (var dirs = Files.newDirectoryStream(root, ".minezone-stage-*")) {
                    if (!dirs.iterator().hasNext()) return;
                }
            }
            try (var channel = FileChannel.open(root.resolve(".minezone-backups.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
                 var lock = channel.lock()) {
                if (stage != null) {
                    if (!actual.isEmpty() && !matches(stage.resolve("backup"), actual, true)) return;
                    // The final inventory can include duplicates that appeared after staging.
                    byte[] plan = Pack.encodeBackups(actual);
                    if (plan.length > MAX_PLAN) return;
                    Files.write(stage.resolve(RECEIPT), plan, StandardOpenOption.CREATE_NEW);
                }
                prune(root, stage, limit(root) - (actual.isEmpty() ? 0 : 1));
            }
        } catch (IOException | RuntimeException failure) {
            // Never roll back a successful installation due to a locked file or an unreadable archive.
            System.err.println("MineZone backup rotation skipped: " + failure);
        }
    }

    private static int limit(Path root) throws IOException {
        var file = root.resolve("config/minezoneauth/installer.properties");
        if (Files.notExists(file, NOFOLLOW_LINKS)) return DEFAULT_LIMIT;
        var properties = new Properties();
        try (var in = new java.io.ByteArrayInputStream(read(file, 65536))) {
            properties.load(in);
        } catch (IllegalArgumentException invalid) {
            return DEFAULT_LIMIT;
        }
        try {
            int value = Integer.parseInt(properties.getProperty("backupLimit", "").strip());
            return value > 0 ? value : DEFAULT_LIMIT;
        } catch (NumberFormatException invalid) {
            return DEFAULT_LIMIT;
        }
    }

    private static boolean ownedStage(Path path) {
        return path.getFileName().toString().matches("\\.minezone-stage-[0-9]+")
                && Files.isDirectory(path, NOFOLLOW_LINKS);
    }

    private static byte[] read(Path file, int max) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("Not a regular backup record");
        try (var in = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            byte[] data = in.readNBytes(max + 1);
            if (data.length > max) throw new IOException("Oversized backup record");
            return data;
        }
    }

    private static Path receipt(Path dir) throws IOException {
        var marker = dir.resolve(RECEIPT);
        if (!Files.notExists(marker, NOFOLLOW_LINKS)) return marker;
        // Older helpers wrote the success line only after apply returned.
        // 1.5.2 predates installer.ready but also copied its standalone helper into the stage.
        if (!Files.isRegularFile(dir.resolve("installer.ready"), NOFOLLOW_LINKS)
                && !Files.isRegularFile(dir.resolve("com/minezone/auth/early/Installer.class"), NOFOLLOW_LINKS))
            return null;
        if (!Files.isRegularFile(dir.resolve("index"), NOFOLLOW_LINKS)
                || !Files.isRegularFile(dir.resolve("keep"), NOFOLLOW_LINKS)) return null;
        String log = new String(read(dir.resolve("install.log"), 256 * 1024), java.nio.charset.StandardCharsets.UTF_8);
        return log.lines().anyMatch("Minezone update complete"::equals) ? dir.resolve("move") : null;
    }

    private static void prune(Path root, Path newest, int available) throws IOException {
        resumeCleanup(root.resolve(LOGS));
        if (newest == null) resumeInterrupted(root.resolve(LOGS), LEGACY_DOWNLOADS);
        Map<Path, FileTime> times = new HashMap<>();
        Map<Path, List<Pack.Backup>> plans = new HashMap<>();
        try (var dirs = Files.newDirectoryStream(root, ".minezone-stage-*")) {
            for (var dir : dirs) {
                if (dir.equals(newest) || !ownedStage(dir)) continue;
                try {
                    if (!Files.notExists(dir.resolve(DownloadJournal.NAME), NOFOLLOW_LINKS)) {
                        if (newest == null) DownloadJournal.recover(dir);
                        continue;
                    }
                    Path marker = receipt(dir);
                    if (marker == null) {
                        if (newest == null) retireInterrupted(dir, LEGACY_DOWNLOADS);
                        continue;
                    }
                    var plan = Pack.decodeBackups(read(marker, MAX_PLAN));
                    if (Files.notExists(dir.resolve("backup"), NOFOLLOW_LINKS)) {
                        if (Files.isDirectory(dir.resolve(EXPIRING), NOFOLLOW_LINKS)) finishExpiry(dir, plan);
                        retireStage(dir);
                        continue;
                    }
                    if (plan.isEmpty()) {
                        // Older installers created backup/ even when nothing moved.
                        if (matches(dir.resolve("backup"), plan, false) && successfulLog(dir.resolve("install.log"))) {
                            Files.delete(dir.resolve("backup"));
                            retireStage(dir);
                        }
                        continue;
                    }
                    if (!matches(dir.resolve("backup"), plan, false)) continue;
                    var stamp = marker.endsWith(RECEIPT) ? marker : dir.resolve("install.log");
                    times.put(dir, Files.getLastModifiedTime(stamp, NOFOLLOW_LINKS));
                    plans.put(dir, plan);
                } catch (IOException | IllegalArgumentException invalid) {
                    // Unrecognized or unfinished backups are never deleted.
                }
            }
        }
        if (plans.size() <= available) return;
        var newestFirst = new ArrayList<>(plans.keySet());
        newestFirst.sort(Comparator.<Path, FileTime>comparing(times::get).thenComparing(Path::toString).reversed());
        for (Path dir : newestFirst) {
            var plan = plans.get(dir);
            var backup = dir.resolve("backup");
            try {
                if (!ownedStage(dir) || !matches(backup, plan, true)) continue;
                if (available > 0) {
                    available--;
                    continue;
                }
                Files.move(backup, dir.resolve(EXPIRING));
                finishExpiry(dir, plan);
                retireStage(dir);
            } catch (IOException | IllegalArgumentException busy) {
                System.err.println("MineZone backup still in use, will retry: " + dir.getFileName());
            }
        }
    }

    // Startup only, under the profile lock. Never infer ownership just from names or age.
    static void retireInterrupted(Path dir, List<Pack.Entry> downloads) throws IOException {
        long cutoff = System.currentTimeMillis() - java.time.Duration.ofDays(1).toMillis();
        if (!ownedStage(dir) || Files.getLastModifiedTime(dir, NOFOLLOW_LINKS).toMillis() >= cutoff
                || !interruptedMatches(dir, downloads, true, cutoff)) return;
        Path logs = dir.getParent().resolve(LOGS);
        if (Files.notExists(logs, NOFOLLOW_LINKS)) Files.createDirectory(logs);
        if (!plainDirectory(logs)) return;
        Path pending = logs.resolve(dir.getFileName() + ".interrupted");
        if (!Files.notExists(pending, NOFOLLOW_LINKS)) return;
        Files.move(dir, pending);
        // Check again under the private name before removing any file. No recursive deletion.
        if (!finishInterrupted(pending, downloads, true, cutoff)) {
            Files.move(pending, dir);
        }
    }

    static void resumeInterrupted(Path logs, List<Pack.Entry> downloads) throws IOException {
        if (!Files.isDirectory(logs, NOFOLLOW_LINKS) || !plainDirectory(logs)) return;
        long cutoff = System.currentTimeMillis() - java.time.Duration.ofDays(1).toMillis();
        try (var dirs = Files.newDirectoryStream(logs, ".minezone-stage-*.interrupted")) {
            for (Path dir : dirs) {
                String name = dir.getFileName().toString();
                if (!name.matches("\\.minezone-stage-[0-9]+\\.interrupted")
                        || !Files.notExists(logs.getParent().resolve(name.replace(".interrupted", "")), NOFOLLOW_LINKS))
                    continue;
                try {
                    if (!plainDirectory(dir)) continue;
                    boolean partial = !Files.notExists(dir.resolve(PARTIAL), NOFOLLOW_LINKS);
                    // Deletion order is fixed. Require at least the last verified JAR on retry.
                    int start = 0;
                    if (!partial) {
                        while (start < downloads.size() && Files.notExists(dir.resolve(downloads.get(start).name()), NOFOLLOW_LINKS))
                            start++;
                    }
                    if (start < downloads.size())
                        finishInterrupted(dir, downloads.subList(start, downloads.size()), partial, cutoff);
                } catch (IOException busy) {
                    System.err.println("MineZone download cleanup postponed: " + name);
                }
            }
        }
    }

    private static boolean finishInterrupted(Path dir, List<Pack.Entry> downloads, boolean partial, long cutoff)
            throws IOException {
        if (!interruptedMatches(dir, downloads, partial, cutoff)) return false;
        // Revalidate each file through the locked handle immediately before unlinking it.
        if (partial && !idleFile(dir.resolve(PARTIAL), 0, null, cutoff, true)) return false;
        for (var entry : downloads)
            if (!idleFile(dir.resolve(entry.name()), entry.size(), entry.hash(), cutoff, true))
                throw new IOException("Download changed during cleanup");
        Files.delete(dir);
        return true;
    }

    static boolean plainDirectory(Path dir) throws IOException {
        var attrs = Files.readAttributes(dir, java.nio.file.attribute.BasicFileAttributes.class, NOFOLLOW_LINKS);
        return attrs.isDirectory() && !attrs.isOther() && !attrs.isSymbolicLink();
    }

    private static boolean interruptedMatches(Path dir, List<Pack.Entry> downloads, boolean partial, long cutoff)
            throws IOException {
        if (!plainDirectory(dir)) return false;
        int count = downloads.size() + (partial ? 1 : 0);
        try (var files = Files.list(dir)) {
            if (files.limit(count + 1L).count() != count) return false;
        }
        if (partial && !idleFile(dir.resolve(PARTIAL), 0, null, cutoff, false)) return false;
        for (var entry : downloads)
            if (!idleFile(dir.resolve(entry.name()), entry.size(), entry.hash(), cutoff, false)) return false;
        return true;
    }

    private static boolean idleFile(Path file, long size, String hash, long cutoff, boolean remove) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return false;
        var before = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (before.size() != size || before.lastModifiedTime().toMillis() >= cutoff || before.isOther()) return false;
        if (file.getFileSystem().supportedFileAttributeViews().contains("unix")
                && !Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS))) return false;
        try (var channel = FileChannel.open(file, StandardOpenOption.READ, NOFOLLOW_LINKS);
             var lock = channel.tryLock(0, Long.MAX_VALUE, true)) {
            if (lock == null || channel.size() != size
                    || (hash != null && !Pack.hashStream(java.nio.channels.Channels.newInputStream(channel)).equals(hash)))
                return false;
            var after = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!after.isRegularFile() || after.size() != size || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey())) return false;
            if (remove) Files.delete(file);
            return true;
        } catch (java.nio.channels.OverlappingFileLockException busy) {
            return false;
        }
    }

    // Only completed installer workspaces with no remaining JARs are eligible.
    private static void retireStage(Path dir) throws IOException {
        if (!ownedStage(dir) || !Files.notExists(dir.resolve("backup"), NOFOLLOW_LINKS)
                || !Files.notExists(dir.resolve(EXPIRING), NOFOLLOW_LINKS)) return;
        Path log = dir.resolve("install.log");
        Pack.decode(read(dir.resolve("index"), MAX_PLAN));
        Pack.decode(read(dir.resolve("keep"), MAX_PLAN));
        Pack.decodeBackups(read(dir.resolve("move"), MAX_PLAN));
        if (!Files.notExists(dir.resolve("remove"), NOFOLLOW_LINKS))
            Pack.decodeBackups(read(dir.resolve("remove"), MAX_PLAN));
        if (Files.notExists(log, NOFOLLOW_LINKS)) {
            // Launcher preload runs synchronously and leaves no helper, ready file or log.
            if (!Files.isRegularFile(dir.resolve(RECEIPT), NOFOLLOW_LINKS)) return;
            try (var files = Files.list(dir)) {
                if (files.count() != 4) return;
            }
        } else {
            if (!successfulLog(log)) return;
            if (!Files.isRegularFile(dir.resolve("installer.ready"), NOFOLLOW_LINKS)
                    && !Files.isRegularFile(dir.resolve("com/minezone/auth/early/Installer.class"), NOFOLLOW_LINKS)) return;
        }
        if (installerFiles(dir) == null) return;
        Path logs = dir.getParent().resolve(LOGS);
        if (Files.notExists(logs, NOFOLLOW_LINKS)) Files.createDirectory(logs);
        if (!Files.isDirectory(logs, NOFOLLOW_LINKS)) return;
        String id = dir.getFileName().toString();
        Path saved = logs.resolve(id + ".log");
        if (Files.isRegularFile(log, NOFOLLOW_LINKS)) {
            if (Files.notExists(saved, NOFOLLOW_LINKS)) Files.copy(log, saved, NOFOLLOW_LINKS);
            if (!Files.isRegularFile(saved, NOFOLLOW_LINKS) || Files.mismatch(log, saved) != -1) return;
        } else if (Files.notExists(saved, NOFOLLOW_LINKS)) {
            Files.writeString(saved, "Minezone update complete\n", StandardOpenOption.CREATE_NEW);
        } else if (!successfulLog(saved)) return;
        // A locked helper can interrupt deletion. The saved log identifies retired work on retry.
        Path pending = logs.resolve(id + ".retiring");
        Files.move(dir, pending);
        finishCleanup(pending);
    }

    private static boolean successfulLog(Path log) throws IOException {
        String output = new String(read(log, 256 * 1024), java.nio.charset.StandardCharsets.UTF_8);
        return output.lines().anyMatch("Minezone update complete"::equals);
    }

    private static void resumeCleanup(Path logs) throws IOException {
        if (!Files.isDirectory(logs, NOFOLLOW_LINKS)) return;
        try (var dirs = Files.newDirectoryStream(logs, ".minezone-stage-*.retiring")) {
            for (Path pending : dirs) {
                String name = pending.getFileName().toString();
                if (!name.matches("\\.minezone-stage-[0-9]+\\.retiring")) continue;
                try {
                    if (successfulLog(logs.resolve(name.replace(".retiring", ".log")))) finishCleanup(pending);
                } catch (IOException busy) {
                    System.err.println("MineZone installer cleanup postponed: " + name);
                }
            }
        }
    }

    private static void finishCleanup(Path dir) throws IOException {
        List<Path> files = installerFiles(dir);
        if (files == null) return;
        for (Path file : files.reversed()) Files.delete(file);
        Files.delete(dir);
    }

    private static List<Path> installerFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) return null;
        var allowed = Set.of("move", "remove", "keep", "index", "installer.ready", "install.log",
                RECEIPT, "minezone-core.bin", "minezone-toml.bin");
        var folders = Set.of("com", "com/minezone", "com/minezone/auth", "com/minezone/auth/early");
        var classes = Set.of("Installer.class", "BackupRetention.class", "DownloadJournal.class", "Pack.class", "Pack$Entry.class",
                "Pack$Backup.class", "UpdatePeer.class", "UpdatePeer$IncompleteResponseException.class",
                "ModInventory.class", "ModInventory$Metadata.class", "ModInventory$RequiredMapException.class",
                "ModInventory$RequiredOptionalModException.class");
        List<Path> contents;
        try (var files = Files.walk(dir, 6)) {
            contents = files.skip(1).limit(64).toList();
        }
        if (contents.size() >= 64) return null;
        for (Path file : contents) {
            String name = dir.relativize(file).toString().replace(java.io.File.separatorChar, '/');
            if (Files.isDirectory(file, NOFOLLOW_LINKS) && folders.contains(name)) continue;
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null;
            if (!allowed.contains(name) && !(file.getParent().equals(dir.resolve("com/minezone/auth/early"))
                    && classes.contains(file.getFileName().toString()))) return null;
        }
        return contents;
    }

    private static void finishExpiry(Path dir, List<Pack.Backup> plan) throws IOException {
        var pending = dir.resolve(EXPIRING);
        var remaining = plan.stream().filter(e -> !Files.notExists(pending.resolve(e.name()), NOFOLLOW_LINKS)).toList();
        if (!matches(pending, remaining, true)) return;
        for (var entry : remaining) Files.delete(pending.resolve(entry.name()));
        Files.delete(pending);
        System.out.println("Expired MineZone backup in " + dir);
    }

    private static boolean matches(Path backup, List<Pack.Backup> plan, boolean verifyHashes) throws IOException {
        if (!Files.isDirectory(backup, NOFOLLOW_LINKS)) return false;
        try (var contents = Files.list(backup)) {
            if (contents.limit(plan.size() + 1L).count() != plan.size()) return false;
        }
        for (var entry : plan) {
            var file = backup.resolve(entry.name());
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) != entry.size()
                    || (verifyHashes && !Pack.hash(file).equals(entry.hash()))) return false;
        }
        return true;
    }
}
