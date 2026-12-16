package com.minezone.auth.storage;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.*;
import java.util.HexFormat;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Server storage. A committed, checked database is the only authority after cutover. */
public final class Sqlite {
    private Sqlite() {}

    @FunctionalInterface
    public interface Import {
        void run(Connection connection, byte[] legacyOrNull) throws Exception;
    }

    private static Path marker(Path db) {
        return db.resolveSibling(db.getFileName() + ".migrated");
    }

    static void privateFile(Path file) throws IOException {
        if (file.getFileSystem().supportedFileAttributeViews().contains("posix"))
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        else Files.createFile(file);
    }

    static Path backups(Path dir) throws IOException {
        Path folder = dir.resolve("backups");
        if (Files.notExists(folder, NOFOLLOW_LINKS)) {
            if (folder.getFileSystem().supportedFileAttributeViews().contains("posix"))
                Files.createDirectory(folder, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            else Files.createDirectory(folder);
        }
        if (!Files.isDirectory(folder, NOFOLLOW_LINKS)) throw new IOException("Invalid backup directory");
        return folder;
    }

    private static boolean hasBackup(Path source, String suffix) throws IOException {
        Path directory = source.getParent().resolve("backups");
        if (Files.notExists(directory, NOFOLLOW_LINKS)) return false;
        String prefix = source.getFileName() + ".";
        try (var files = Files.list(backups(source.getParent()))) {
            return files.anyMatch(p -> p.getFileName().toString().startsWith(prefix)
                    && p.getFileName().toString().endsWith(suffix));
        }
    }

    public static Connection open(Path db) throws SQLException {
        db = db.toAbsolutePath().normalize();
        if (!Files.isRegularFile(db, NOFOLLOW_LINKS)) {
            if (!Files.notExists(db, NOFOLLOW_LINKS) || !Files.notExists(marker(db), NOFOLLOW_LINKS))
                throw new SQLException("Database missing or inaccessible: " + db.getFileName());
            try {
                if (hasBackup(db, ".snapshot")) throw new IOException("Missing database with retained snapshots");
                privateFile(db);
            } catch (IOException e) {
                throw new SQLException("Cannot create database", e);
            }
        }
        // NeoForge module layers do not always expose JDBC service providers to DriverManager.
        var properties = new java.util.Properties();
        properties.setProperty("open_mode", "2"); // SQLITE_OPEN_READWRITE without CREATE
        Connection c = new org.sqlite.JDBC().connect("jdbc:sqlite:" + db.toUri().toASCIIString(), properties);
        try (Statement s = c.createStatement()) {
            s.execute("PRAGMA busy_timeout=3000");
            s.execute("PRAGMA foreign_keys=ON");
            s.execute("PRAGMA synchronous=FULL");
            return c;
        } catch (SQLException e) {
            c.close();
            throw e;
        }
    }

    static void check(Connection c) throws SQLException {
        try (var s = c.createStatement(); var r = s.executeQuery("PRAGMA integrity_check")) {
            if (!r.next() || !"ok".equals(r.getString(1)) || r.next())
                throw new SQLException("SQLite integrity check failed");
        }
        try (var s = c.createStatement(); var r = s.executeQuery("PRAGMA foreign_key_check")) {
            if (r.next()) throw new SQLException("SQLite foreign key check failed");
        }
    }

    private static String hash(byte[] bytes) {
        if (bytes == null) return "none";
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static byte[] read(Path path) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IOException("Unreadable " + path.getFileName());
        return Files.readAllBytes(path);
    }

    static void publish(Path path, byte[] data) throws IOException {
        Path temp = Files.createTempFile(path.getParent(), ".mz-", ".tmp");
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE)) {
                var bytes = ByteBuffer.wrap(data);
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
            }
            if (!MessageDigest.isEqual(data, Files.readAllBytes(temp))) throw new IOException("Backup verification failed");
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String verify(Path db, String fingerprint) throws SQLException, IOException {
        if (!Files.isRegularFile(db, NOFOLLOW_LINKS) || Files.size(db) == 0)
            throw new IOException("Missing or empty " + db.getFileName());
        try (Connection c = open(db); var s = c.createStatement()) {
            check(c);
            try (var r = s.executeQuery("SELECT version, source_sha256, identity FROM mz_import")) {
                if (!r.next() || r.getInt(1) != 1) throw new IOException("Unsupported migration version");
                String original = r.getString(2);
                String identity = r.getString(3);
                if (identity == null || identity.isBlank() || original == null || r.next())
                    throw new IOException("Missing migration identity");
                if (!"none".equals(fingerprint) && !fingerprint.equals(original))
                    throw new IOException("Legacy JSON changed after migration: " + db.getFileName());
                return identity;
            }
        }
    }

    public static synchronized void migrate(Path db, Path legacy, Import importer) throws IOException {
        db = db.toAbsolutePath().normalize();
        Files.createDirectories(db.getParent());
        Path marker = marker(db);
        byte[] source = read(legacy);
        String fingerprint = hash(source);
        byte[] receipt = read(marker);
        try {
            if (Files.notExists(db, NOFOLLOW_LINKS)) {
                if (receipt != null || hasBackup(db, ".snapshot"))
                    throw new IOException("Migrated database missing: " + db.getFileName());
                if (source == null && hasBackup(legacy, ".original"))
                    throw new IOException("Legacy source missing with retained backups: " + legacy.getFileName());
                if (source != null) {
                    Path backup = backups(db.getParent()).resolve(legacy.getFileName() + "." + fingerprint + ".original");
                    if (Files.notExists(backup, NOFOLLOW_LINKS)) publish(backup, source);
                    if (!fingerprint.equals(hash(read(backup)))) throw new IOException("Legacy backup mismatch");
                }
                Path temp = Files.createTempFile(db.getParent(), ".import-", ".tmp");
                try {
                    try (Connection c = open(temp)) {
                        c.setAutoCommit(false);
                        try {
                            importer.run(c, source);
                            try (var s = c.createStatement()) {
                                s.execute("CREATE TABLE mz_import(version INTEGER, source_sha256 TEXT, identity TEXT)");
                            }
                            try (var s = c.prepareStatement("INSERT INTO mz_import VALUES(1,?,?)")) {
                                s.setString(1, fingerprint);
                                s.setString(2, UUID.randomUUID().toString());
                                s.executeUpdate();
                            }
                            check(c);
                            c.commit();
                        } catch (Exception e) {
                            c.rollback();
                            throw e;
                        }
                    }
                    verify(temp, fingerprint);
                    if (!fingerprint.equals(hash(read(legacy)))) throw new IOException("Legacy data changed during import");
                    if (!Files.notExists(db, NOFOLLOW_LINKS)) throw new IOException("Concurrent database creation");
                    Files.move(temp, db, StandardCopyOption.ATOMIC_MOVE);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            String identity = verify(db, fingerprint);
            byte[] expected = identity.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            if (receipt == null) publish(marker, expected);
            else if (!MessageDigest.isEqual(expected, receipt)) throw new IOException("Migration identity mismatch");
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("SQLite migration failed for " + db.getFileName(), e);
        }
    }
}
