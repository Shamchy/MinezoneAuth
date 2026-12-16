package com.minezone.auth.storage;

import com.minezone.auth.CryptoUtil;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class StorageSafetyTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void failedImportDoesNotPublishAndAllowsRetry() throws Exception {
        Path dir = temp.newFolder("Данные игрока #1").toPath();
        Path old = dir.resolve("accounts.json"), db = dir.resolve("accounts.db");
        Files.writeString(old, "{}");
        assertThrows(IOException.class, () -> Sqlite.migrate(db,old,(c, bytes) -> {
            c.createStatement().execute("CREATE TABLE partial(x INTEGER)");
            throw new IOException("Injected import failure");
        }));
        assertFalse(Files.exists(db));
        assertFalse(Files.exists(dir.resolve("accounts.db.migrated")));
        try (var files = Files.list(dir.resolve("backups"))) {
            assertEquals("{}", Files.readString(files.findFirst().orElseThrow()));
        }
        assertTrue(new AccountStore(dir).load().isEmpty());
        Files.writeString(old, "{ }");
        assertThrows(IOException.class, () -> new AccountStore(dir));
        assertEquals("{ }", Files.readString(old));
    }

    @Test public void restoreVerifiedSnapshotAndRejectMissingOrReplacedDb() throws Exception {
        Path dir = temp.newFolder().toPath();
        Path db = dir.resolve("accounts.db");
        Files.writeString(dir.resolve("accounts.json"), "{}");
        var store = new AccountStore(dir);
        String salt = CryptoUtil.generateSalt();
        var user = new AccountStore.Account(salt, CryptoUtil.hash("test-account",salt), null,null,0);
        store.save("Owner",user);
        DatabaseBackups.snapshot(db);
        Path backup;
        try (var files = Files.list(dir.resolve("backups"))) {
            backup = files.filter(p -> p.toString().endsWith(".snapshot")).findFirst().orElseThrow();
        }
        Files.delete(db);
        assertThrows(IOException.class, () -> new AccountStore(dir));
        assertFalse(Files.exists(db));
        Files.writeString(db, "damaged");
        assertThrows(IOException.class, () -> new AccountStore(dir));
        Files.delete(db);
        Files.copy(backup, db);
        assertEquals(user,new AccountStore(dir).load().get("Owner"));
        Path other = temp.newFolder().toPath();
        new AccountStore(other);
        Files.copy(other.resolve("accounts.db"),db,java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        assertThrows(IOException.class, () -> new AccountStore(dir));
        Files.delete(db);
        Files.delete(dir.resolve("accounts.db.migrated"));
        assertThrows(IOException.class, () -> new AccountStore(dir));
    }

    @Test public void historyCannotSilentlyRestartEmptyAfterLoss() throws Exception {
        Path db = temp.newFolder().toPath().resolve("updates.db");
        try (var c = Sqlite.open(db); var stmt = c.createStatement()) {
            stmt.execute("CREATE TABLE sample(id INTEGER)");
        }
        DatabaseBackups.snapshot(db);
        Files.delete(db);
        assertThrows(java.sql.SQLException.class, () -> Sqlite.open(db));
        assertFalse(Files.exists(db));
    }

    @Test public void storageGuardRejectsLostOrReplacedDirectoryAndAllowsMatchingRecovery() throws Exception {
        Path config = temp.newFolder().toPath();
        Path directory = config.resolve("minezoneauth");
        StorageGuard.verifyBeforeOpen(directory);
        assertFalse(Files.exists(directory));
        createStores(directory);
        StorageGuard.markReady(directory);
        Path saved = Files.move(directory, config.resolve("saved-storage"));
        assertThrows(IOException.class, () -> StorageGuard.verifyBeforeOpen(directory));
        assertFalse(Files.exists(directory));
        createStores(directory);
        assertThrows(IOException.class, () -> StorageGuard.verifyBeforeOpen(directory));
        Files.move(directory, config.resolve("wrong-storage"));
        Files.move(saved, directory);
        StorageGuard.verifyBeforeOpen(directory);
        StorageGuard.markReady(directory);
    }

    @Test public void storageGuardChecksAllEstablishedDatabasesBeforeOpeningAnyStore() throws Exception {
        Path directory = temp.newFolder().toPath().resolve("minezoneauth");
        createStores(directory);
        StorageGuard.verifyBeforeOpen(directory);
        Path regions = directory.resolve("regions.db");
        Path saved = Files.move(regions, directory.resolve("regions-preserved.db"));
        assertThrows(IOException.class, () -> StorageGuard.verifyBeforeOpen(directory));
        assertFalse(Files.exists(regions));
        Files.move(saved, regions);
        StorageGuard.markReady(directory);
        Path updates = directory.resolve("updates.db");
        Files.delete(updates);
        assertThrows(IOException.class, () -> StorageGuard.verifyBeforeOpen(directory));
        assertFalse(Files.exists(updates));
    }

    @Test public void retainedLegacyCopyPreventsAnEmptyImportAfterSourceLoss() throws Exception {
        Path directory = temp.newFolder().toPath();
        Path accounts = directory.resolve("accounts.json");
        Files.writeString(accounts, "{}");
        assertThrows(IOException.class, () -> Sqlite.migrate(directory.resolve("accounts.db"), accounts, (db, data) -> {
            throw new IOException("Injected import failure");
        }));
        Files.delete(accounts);
        assertThrows(IOException.class, () -> new AccountStore(directory));
        assertFalse(Files.exists(directory.resolve("accounts.db")));
        Files.writeString(accounts, "{}");
        assertTrue(new AccountStore(directory).load().isEmpty());
    }

    @Test public void failedBackupIsReportedBesideSuccessfulDatabaseCopies() throws Exception {
        Path directory = temp.newFolder().toPath().resolve("minezoneauth");
        createStores(directory);
        Files.delete(directory.resolve("updates.db"));
        try {
            DatabaseBackups.start(directory);
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            List<DatabaseBackups.Status> status;
            do {
                status = DatabaseBackups.status();
                if (status.stream().anyMatch(DatabaseBackups.Status::failed)) break;
                Thread.sleep(20);
            } while (System.nanoTime() < deadline);
            assertEquals(4, status.size());
            assertEquals(3L, status.stream().filter(s -> s.lastSuccess() != null && !s.failed()).count());
            assertEquals(List.of("updates.db"), status.stream().filter(DatabaseBackups.Status::failed)
                    .map(DatabaseBackups.Status::database).toList());
        } finally {
            DatabaseBackups.stop();
        }
    }

    private static void createStores(Path directory) throws Exception {
        new AccountStore(directory);
        new RegionStore(directory);
        new RoleStore(directory, Set.of());
        try (var connection = Sqlite.open(directory.resolve("updates.db")); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE sample(id INTEGER)");
        }
    }

    @Test public void largeImportRetainsAllNamesOnRestart() throws Exception {
        Path dir = temp.newFolder().toPath();
        String salt = CryptoUtil.generateSalt();
        String hash = CryptoUtil.hash("migration-fixture",salt);
        var source = new com.google.gson.JsonObject();
        for (int i = 0; i < 5000; i++) {
            var row = new com.google.gson.JsonObject();
            row.addProperty("salt",salt);
            row.addProperty("hash",hash);
            row.addProperty("lastAuth",i);
            source.add("Player" + i,row);
        }
        Files.writeString(dir.resolve("accounts.json"),source.toString());
        var first = new AccountStore(dir).load();
        assertEquals(source.keySet(), first.keySet());
        assertEquals(4999,first.get("Player4999").lastAuth());
        assertEquals(first, new AccountStore(dir).load());
    }
}
