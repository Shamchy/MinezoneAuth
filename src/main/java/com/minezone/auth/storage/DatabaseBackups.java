package com.minezone.auth.storage;

import java.io.IOException;
import java.nio.file.*;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** SQLite copies a consistent snapshot even when logins or the history writer are active. */
public final class DatabaseBackups {
    private static volatile BackupRun current;
    private static final System.Logger LOG = System.getLogger(DatabaseBackups.class.getName());
    private static final int KEEP = 14;

    private DatabaseBackups() {}

    public record Status(String database, Instant lastSuccess, boolean failed) {}

    private static final class BackupRun {
        private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread worker = new Thread(r, "MineZone SQLite backup");
            worker.setDaemon(true);
            return worker;
        });
        private volatile Map<String, Status> results = Map.of();

        private void snapshotAll(Path directory) {
            var updated = new HashMap<>(results);
            for (String name : StorageGuard.DATABASES) {
                var previous = updated.get(name);
                try {
                    snapshot(directory.resolve(name));
                    updated.put(name, new Status(name, Instant.now(), false));
                } catch (Exception failure) {
                    updated.put(name, new Status(name, previous == null ? null : previous.lastSuccess(), true));
                    LOG.log(System.Logger.Level.ERROR, "Backup failed for " + name, failure);
                }
                results = Map.copyOf(updated);
            }
        }
    }

    public static synchronized void start(Path directory) {
        if (current != null) throw new IllegalStateException("Backup scheduler already running");
        var run = new BackupRun();
        current = run;
        run.executor.scheduleWithFixedDelay(() -> run.snapshotAll(directory), 0, 24, TimeUnit.HOURS);
    }

    public static List<Status> status() {
        var run = current;
        var results = run == null ? Map.<String, Status>of() : run.results;
        return StorageGuard.DATABASES.stream()
                .map(name -> results.getOrDefault(name, new Status(name, null, false))).toList();
    }

    public static synchronized void stop() {
        var run = current;
        if (run == null) return;
        var executor = run.executor;
        executor.shutdown();
        try {
            if (!executor.awaitTermination(15, TimeUnit.SECONDS)) executor.shutdownNow();
        } catch (InterruptedException interrupted) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        current = null;
    }

    static void snapshot(Path db) throws IOException, SQLException {
        if (!Files.isRegularFile(db, LinkOption.NOFOLLOW_LINKS) || Files.size(db) == 0)
            throw new IOException("Missing snapshot source");
        Path backups = Sqlite.backups(db.getParent());
        String prefix = db.getFileName() + ".";
        Path temp = Files.createTempFile(backups, ".sqlite-", ".tmp");
        try {
            try (var connection = Sqlite.open(db); var statement = connection.prepareStatement("VACUUM INTO ?")) {
                statement.setString(1, temp.toAbsolutePath().toString());
                statement.execute();
            }
            try (var copy = Sqlite.open(temp)) {
                Sqlite.check(copy);
            }
            Files.move(temp, backups.resolve(prefix + System.currentTimeMillis() + ".snapshot"), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
        Pattern owned = Pattern.compile(Pattern.quote(prefix) + "[0-9]{13}\\.snapshot");
        try (var files = Files.list(backups)) {
            for (Path old : files.filter(p -> owned.matcher(p.getFileName().toString()).matches())
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator.reverseOrder()).skip(KEEP).toList()) {
                Files.delete(old);
            }
        }
    }
}
