package com.minezone.auth.early;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.storage.Sqlite;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** One worker batches writes and prepares snapshots. Login and panel requests only touch memory. */
final class SyncHistory implements AutoCloseable {
    private static final long RETENTION_MS = Duration.ofDays(30).toMillis();
    private static final long CLEANUP_INTERVAL_MS = Duration.ofMinutes(5).toMillis();
    static final int VISIBLE_HISTORY = 300;
    private static final int MAX_ROWS = 10_000;
    private static final int MAX_PENDING = MAX_ROWS;
    private static final int PREVIEW_ROWS = 1_000 + VISIBLE_HISTORY + 1;
    private static final Gson JSON = new Gson();
    private static final java.lang.reflect.Type FILES = new TypeToken<List<String>>() {}.getType();

    enum State { REPORT, UNVERIFIED, CLEAN }

    record Key(UUID player, long attempt, State state) {}

    record Attempt(Key key, String name, long firstSeen, long seen, List<String> files,
                   boolean duplicates, boolean failed, boolean repeated, String announced,
                   int attempts, boolean downloaded, List<String> comparisonFiles) {}

    record Preview(Key key, long seen, String summary) {}

    private record Write(Attempt attempt, String summary) {}

    private final Path db;
    private final LongSupplier clock;
    private final ScheduledExecutorService writer;
    private final LinkedHashMap<Key, Write> pending = new LinkedHashMap<>();
    private volatile List<Preview> previews;
    private long nextCleanup;
    private boolean overflowLogged;
    private boolean failureLogged;

    SyncHistory(Path db, LongSupplier clock) throws SQLException {
        this.db = db;
        this.clock = clock;
        try (var connection = Sqlite.open(db)) {
            initialize(connection);
            long now = clock.getAsLong();
            trim(connection, now);
            previews = readPreviews(connection, now);
            nextCleanup = now + CLEANUP_INTERVAL_MS;
        }
        writer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "MineZone sync history");
            thread.setDaemon(true);
            return thread;
        });
    }

    private static void initialize(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            try (var version = statement.executeQuery("PRAGMA user_version")) {
                if (!version.next() || version.getInt(1) > 1)
                    throw new SQLException("Unsupported sync history database version");
            }
            try (var integrity = statement.executeQuery("PRAGMA quick_check")) {
                if (!integrity.next() || !"ok".equals(integrity.getString(1)))
                    throw new SQLException("Sync history database failed its integrity check");
            }
            connection.setAutoCommit(false);
            try {
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS update_attempts (
                            player TEXT NOT NULL, attempt INTEGER NOT NULL, kind TEXT NOT NULL,
                            name TEXT NOT NULL, first_seen INTEGER NOT NULL, seen INTEGER NOT NULL,
                            files TEXT NOT NULL, duplicates INTEGER NOT NULL, failed INTEGER NOT NULL,
                            repeated INTEGER NOT NULL, announced TEXT, summary TEXT NOT NULL,
                            UNIQUE (player, attempt, kind)
                        )
                        """);
                // 1.11.x uses explicit column lists and rejects user_version > 1.
                // Keep this additive extension readable on rollback.
                int columns;
                try (var row = statement.executeQuery("""
                        SELECT count(*) FROM pragma_table_info('update_attempts')
                        WHERE name IN ('attempts', 'downloaded', 'comparison_files')
                        """)) {
                    row.next();
                    columns = row.getInt(1);
                }
                if (columns == 0) {
                    statement.executeUpdate("ALTER TABLE update_attempts ADD COLUMN attempts INTEGER NOT NULL DEFAULT 1");
                    statement.executeUpdate("ALTER TABLE update_attempts ADD COLUMN downloaded INTEGER NOT NULL DEFAULT 0");
                    statement.executeUpdate("ALTER TABLE update_attempts ADD COLUMN comparison_files TEXT NOT NULL DEFAULT '[]'");
                    // A legacy repeat flag establishes at least two attempts.
                    statement.executeUpdate("UPDATE update_attempts SET attempts = 2 WHERE repeated <> 0");
                } else if (columns != 3) {
                    throw new SQLException("Incomplete update attempt columns");
                }
                statement.executeUpdate("PRAGMA user_version = 1");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS update_attempts_seen ON update_attempts(seen)");
                connection.commit();
            } catch (SQLException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(true);
            }
        }
    }

    void start() {
        writer.scheduleWithFixedDelay(this::flush, 1, 1, TimeUnit.SECONDS);
    }

    synchronized void record(Attempt attempt, String summary) {
        if (pending.size() >= MAX_PENDING && !pending.containsKey(attempt.key())) {
            if (!overflowLogged) {
                MinezoneAuth.LOGGER.error("MineZone update history backlog is full; some history may be incomplete");
                overflowLogged = true;
            }
            return;
        }
        pending.put(attempt.key(), new Write(attempt, summary));
    }

    List<Preview> previews() {
        return previews;
    }

    List<Attempt> active(long cutoff, int maxPlayersPerState) throws SQLException {
        List<Attempt> result = new ArrayList<>();
        try (var connection = Sqlite.open(db);
             var query = connection.prepareStatement("""
                     WITH classified AS (
                         SELECT *, kind = 'UNVERIFIED' AS unverified,
                           ROW_NUMBER() OVER (
                             PARTITION BY player, (kind = 'UNVERIFIED') ORDER BY attempt DESC, rowid DESC
                           ) AS latest
                         FROM update_attempts WHERE seen > ?
                     ), candidates AS (
                         SELECT *, ROW_NUMBER() OVER (PARTITION BY unverified ORDER BY seen DESC, attempt DESC)
                           AS state_row
                         FROM classified c
                         WHERE latest = 1 AND kind <> 'CLEAN' AND (
                           unverified = 0 OR NOT EXISTS (
                             SELECT 1 FROM update_attempts newer WHERE newer.player = c.player
                               AND newer.kind <> 'UNVERIFIED' AND newer.attempt >= c.attempt
                           )
                         )
                     )
                     SELECT * FROM candidates WHERE state_row <= ? ORDER BY seen, attempt
                     """)) {
            query.setLong(1, cutoff);
            query.setInt(2, maxPlayersPerState);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    List<String> files = JSON.fromJson(rows.getString("files"), FILES);
                    result.add(new Attempt(key(rows), rows.getString("name"), rows.getLong("first_seen"),
                            rows.getLong("seen"), List.copyOf(files), rows.getBoolean("duplicates"),
                            rows.getBoolean("failed"), rows.getBoolean("repeated"), rows.getString("announced"),
                            rows.getInt("attempts"), rows.getBoolean("downloaded"),
                            List.copyOf(JSON.fromJson(rows.getString("comparison_files"), FILES))));
                }
            }
        }
        return result;
    }

    private void flush() {
        long now = clock.getAsLong();
        List<Write> batch;
        synchronized (this) {
            if (pending.isEmpty() && now < nextCleanup) return;
            batch = List.copyOf(pending.values());
            pending.clear();
        }
        try (var connection = Sqlite.open(db)) {
            connection.setAutoCommit(false);
            write(connection, batch);
            trim(connection, now);
            var view = readPreviews(connection, now);
            connection.commit();
            previews = view;
            nextCleanup = now + CLEANUP_INTERVAL_MS;
            failureLogged = false;
            synchronized (this) {
                if (pending.size() < MAX_PENDING) overflowLogged = false;
            }
        } catch (SQLException | RuntimeException error) {
            synchronized (this) {
                var retry = new LinkedHashMap<Key, Write>();
                for (Write row : batch) retry.put(row.attempt().key(), row);
                retry.putAll(pending);
                if (retry.size() > MAX_PENDING && !overflowLogged) {
                    MinezoneAuth.LOGGER.error("MineZone update history backlog is full; some history may be incomplete");
                    overflowLogged = true;
                }
                while (retry.size() > MAX_PENDING) retry.pollFirstEntry();
                pending.clear();
                pending.putAll(retry);
            }
            if (!failureLogged) {
                MinezoneAuth.LOGGER.error("MineZone update history could not be saved; retrying", error);
                failureLogged = true;
            }
        }
    }

    private static void write(Connection connection, List<Write> batch) throws SQLException {
        try (var insert = connection.prepareStatement("""
                INSERT INTO update_attempts
                    (player, attempt, kind, name, first_seen, seen, files, duplicates, failed, repeated, announced, summary,
                     attempts, downloaded, comparison_files)
                SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                WHERE ? <> 'CLEAN' OR (
                  SELECT kind FROM update_attempts WHERE player = ?
                  ORDER BY attempt DESC, rowid DESC LIMIT 1
                ) <> 'CLEAN'
                ON CONFLICT(player, attempt, kind) DO UPDATE SET
                    first_seen = excluded.first_seen, seen = excluded.seen, files = excluded.files,
                    duplicates = excluded.duplicates, failed = excluded.failed, repeated = excluded.repeated,
                    announced = excluded.announced, name = excluded.name, summary = excluded.summary,
                    attempts = excluded.attempts, downloaded = excluded.downloaded,
                    comparison_files = excluded.comparison_files
                """)) {
            for (Write row : batch) {
                Attempt attempt = row.attempt();
                Key key = attempt.key();
                insert.setString(1, key.player().toString());
                insert.setLong(2, key.attempt());
                insert.setString(3, key.state().name());
                insert.setString(4, attempt.name());
                insert.setLong(5, attempt.firstSeen());
                insert.setLong(6, attempt.seen());
                insert.setString(7, JSON.toJson(attempt.files()));
                insert.setBoolean(8, attempt.duplicates());
                insert.setBoolean(9, attempt.failed());
                insert.setBoolean(10, attempt.repeated());
                insert.setString(11, attempt.announced());
                insert.setString(12, row.summary());
                insert.setInt(13, attempt.attempts());
                insert.setBoolean(14, attempt.downloaded());
                insert.setString(15, JSON.toJson(attempt.comparisonFiles()));
                insert.setString(16, key.state().name());
                insert.setString(17, key.player().toString());
                insert.executeUpdate();
            }
        }
    }

    private static void trim(Connection connection, long now) throws SQLException {
        try (var expire = connection.prepareStatement("DELETE FROM update_attempts WHERE seen <= ?")) {
            expire.setLong(1, now - RETENTION_MS);
            expire.executeUpdate();
        }
        try (var limit = connection.prepareStatement("""
                DELETE FROM update_attempts WHERE rowid IN (
                    SELECT rowid FROM update_attempts ORDER BY seen DESC, rowid DESC LIMIT -1 OFFSET ?
                )
                """)) {
            limit.setInt(1, MAX_ROWS);
            limit.executeUpdate();
        }
    }

    private static List<Preview> readPreviews(Connection connection, long now) throws SQLException {
        var result = new ArrayList<Preview>();
        try (var query = connection.prepareStatement("""
                SELECT player, attempt, kind, seen, summary FROM update_attempts
                WHERE seen > ? ORDER BY seen DESC, rowid DESC LIMIT ?
                """)) {
            query.setLong(1, now - RETENTION_MS);
            query.setInt(2, PREVIEW_ROWS);
            try (var rows = query.executeQuery()) {
                while (rows.next()) result.add(new Preview(key(rows), rows.getLong("seen"), rows.getString("summary")));
            }
        }
        return List.copyOf(result);
    }

    private static Key key(ResultSet rows) throws SQLException {
        return new Key(UUID.fromString(rows.getString("player")), rows.getLong("attempt"),
                State.valueOf(rows.getString("kind")));
    }

    @Override public void close() {
        writer.shutdown();
        try {
            if (!writer.awaitTermination(15, TimeUnit.SECONDS)) {
                writer.shutdownNow();
                MinezoneAuth.LOGGER.error("MineZone update history writer did not stop in time");
                return;
            }
            flush();
            synchronized (this) {
                if (!pending.isEmpty())
                    MinezoneAuth.LOGGER.error("MineZone update history stopped with unsaved reports");
            }
        } catch (InterruptedException error) {
            writer.shutdownNow();
            Thread.currentThread().interrupt();
            MinezoneAuth.LOGGER.error("MineZone update history interrupted during shutdown", error);
        }
    }
}
