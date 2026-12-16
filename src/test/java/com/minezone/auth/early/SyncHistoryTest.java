package com.minezone.auth.early;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class SyncHistoryTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final UUID player = UUID.randomUUID();
    private final UUID legacy = UUID.randomUUID();
    private long clock = 1_767_225_600_000L;

    @After public void stop() {
        SyncTracker.stop();
        SyncTracker.clear();
    }

    private void start(Path db) throws IOException {
        SyncTracker.start(db, () -> clock);
    }

    private void restart(Path db) throws IOException {
        stop();
        start(db);
    }

    @Test public void savesDetailsAndFailureOnShutdownAndRehydratesWithoutRepeatAlert() throws IOException {
        Path db = temp.getRoot().toPath().resolve("updates.db");
        start(db);
        long origin = clock;
        SyncTracker.begin(player, "Miner", SyncReport.DUPLICATES, origin);
        SyncTracker.details(player, origin, List.of("map.jar"));
        SyncTracker.failed(player, origin, ++clock);
        assertFalse(SyncTracker.alerts(clock).isEmpty());

        SyncTracker.withoutReport(legacy, "Legacy", ++clock);
        SyncTracker.requested(legacy, "auth.jar", ++clock);

        restart(db);
        var active = SyncTracker.list(null, clock);
        assertTrue(active.stream().anyMatch(line -> line.contains("Miner") && line.contains("сбой проверки")));
        assertTrue(SyncTracker.list("Miner", clock).contains("map.jar"));
        assertTrue(SyncTracker.list("Legacy", clock).contains("auth.jar"));
        assertTrue(SyncTracker.alerts(clock).isEmpty());
        assertTrue(SyncTracker.snapshot(clock).stream().noneMatch(line -> line.startsWith("История")));
    }

    @Test public void cleanResolvesBothKindsOfReportAndHistoryStillShowsTheAttempt() throws IOException {
        Path db = temp.getRoot().toPath().resolve("updates.db");
        start(db);
        long origin = clock;
        SyncTracker.begin(player, "Miner", SyncReport.UPDATE, origin);
        SyncTracker.details(player, origin, List.of("tab.jar"));
        SyncTracker.withoutReport(player, "Miner", ++clock);
        SyncTracker.requested(player, "auth.jar", ++clock);
        SyncTracker.begin(player, "Miner", SyncReport.CLEAN, ++clock);
        SyncTracker.begin(player, "Miner", SyncReport.CLEAN, ++clock);
        SyncTracker.begin(legacy, "Ordinary", SyncReport.CLEAN, ++clock);

        restart(db);
        assertTrue(SyncTracker.list(null, clock).isEmpty());
        var history = SyncTracker.snapshot(clock);
        assertTrue(history.getFirst().contains("обновление подтверждено"));
        assertTrue(history.stream().anyMatch(row -> row.contains("История") && row.contains("tab.jar")));
        assertTrue(history.stream().anyMatch(row -> row.contains("История") && row.contains("auth.jar")));
        assertFalse(history.stream().anyMatch(row -> row.contains("Ordinary")));
        assertTrue(history.stream().filter(row -> row.contains("обновление подтверждено")).count() == 1);
    }

    @Test public void keepsLegacyStreakAndPendingComparisonAcrossRestart() throws IOException {
        Path db = temp.getRoot().toPath().resolve("updates.db");
        start(db);
        SyncTracker.downloaded(legacy, "Legacy", clock, List.of("auth.jar"));
        SyncTracker.downloaded(legacy, "Legacy", ++clock, List.of("auth.jar"));

        SyncTracker.begin(player, "Miner", SyncReport.UPDATE, ++clock);
        SyncTracker.details(player, clock, List.of("map.jar"));
        SyncTracker.begin(player, "Miner", SyncReport.UPDATE, ++clock);

        restart(db);
        var legacyLine = SyncTracker.list("Legacy", clock).getFirst();
        assertTrue(legacyLine.contains("попыток 2"));
        assertTrue(legacyLine.contains("выдача файлов без подтверждения"));
        SyncTracker.details(player, clock, List.of("tab.jar"));
        assertFalse(SyncTracker.list("Miner", clock).getFirst().contains("попыток"));
        SyncTracker.downloaded(legacy, "Legacy", ++clock, List.of("auth.jar"));
        assertTrue(SyncTracker.list("Legacy", clock).getFirst().contains("попыток 3"));

        SyncTracker.begin(legacy, "Legacy", SyncReport.CLEAN, ++clock);
        restart(db);
        assertTrue(SyncTracker.list("Legacy", clock).isEmpty());
        assertTrue(SyncTracker.snapshot(clock).stream().anyMatch(row -> row.contains("попыток 3")));
    }

    @Test public void migratesExistingAttemptHistoryAndPreservesDetails() throws Exception {
        Path db = temp.getRoot().toPath().resolve("updates.db");
        try (var connection = com.minezone.auth.storage.Sqlite.open(db);
             var sql = connection.createStatement()) {
            sql.executeUpdate("""
                    CREATE TABLE update_attempts (
                        player TEXT NOT NULL, attempt INTEGER NOT NULL, kind TEXT NOT NULL,
                        name TEXT NOT NULL, first_seen INTEGER NOT NULL, seen INTEGER NOT NULL,
                        files TEXT NOT NULL, duplicates INTEGER NOT NULL, failed INTEGER NOT NULL,
                        repeated INTEGER NOT NULL, announced TEXT, summary TEXT NOT NULL,
                        UNIQUE (player, attempt, kind)
                    )
                    """);
            sql.executeUpdate("PRAGMA user_version = 1");
            try (var row = connection.prepareStatement("""
                    INSERT INTO update_attempts VALUES (?, ?, 'REPORT', 'Miner', ?, ?,
                        '["map.jar"]', 0, 0, 1, 'REPEATED', 'saved summary')
                    """)) {
                row.setString(1, player.toString());
                row.setLong(2, clock);
                row.setLong(3, clock - 1);
                row.setLong(4, clock);
                row.executeUpdate();
            }
        }
        start(db);
        try (var connection = com.minezone.auth.storage.Sqlite.open(db);
             var sql = connection.createStatement();
             var version = sql.executeQuery("PRAGMA user_version")) {
            assertTrue(version.next());
            org.junit.Assert.assertEquals(1, version.getInt(1));
        }
        assertTrue(SyncTracker.list("Miner", clock).getFirst().contains("попыток 2"));
        assertTrue(SyncTracker.list("Miner", clock).contains("map.jar"));
        assertTrue(SyncTracker.alerts(clock).isEmpty());
        SyncTracker.begin(player, "Miner", SyncReport.UPDATE, ++clock);
        SyncTracker.details(player, clock, List.of("map.jar"));
        restart(db);
        assertTrue(SyncTracker.list("Miner", clock).getFirst().contains("попыток 3"));
        assertTrue(SyncTracker.snapshot(clock).stream().anyMatch(row -> row.contains("saved summary")));
    }

    @Test public void activeAndHistoryHaveDifferentRetention() throws IOException {
        Path db = temp.getRoot().toPath().resolve("updates.db");
        start(db);
        SyncTracker.begin(player, "Miner", SyncReport.UPDATE, clock);
        clock += Duration.ofHours(24).toMillis();
        restart(db);
        assertTrue(SyncTracker.list(null, clock).isEmpty());
        assertTrue(SyncTracker.snapshot(clock).getFirst().startsWith("История"));

        clock += Duration.ofDays(29).toMillis();
        restart(db);
        assertTrue(SyncTracker.snapshot(clock).isEmpty());
    }

    @Test public void corruptDatabaseIsPreserved() throws IOException {
        Path db = temp.newFile("updates.db").toPath();
        byte[] before = "invalid SQLite content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(db, before);
        assertThrows(IOException.class, () -> start(db));
        assertArrayEquals(before, Files.readAllBytes(db));
    }
}
