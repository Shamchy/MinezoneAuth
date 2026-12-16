package com.minezone.auth.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Records the storage set outside the directory it protects. */
public final class StorageGuard {
    static final List<String> DATABASES = List.of("accounts.db", "regions.db", "permissions.db", "updates.db");
    private static final String STATE_FILE = "minezoneauth-storage.state";

    private StorageGuard() {}

    /** Run before any store can create a missing database. */
    public static void verifyBeforeOpen(Path directory) throws IOException {
        if (!Files.notExists(directory, NOFOLLOW_LINKS) && !Files.isDirectory(directory, NOFOLLOW_LINKS))
            throw new IOException("Invalid MinezoneAuth storage directory");

        Path state = directory.resolveSibling(STATE_FILE);
        if (!Files.notExists(state, NOFOLLOW_LINKS)) {
            verifyState(directory, state);
            return;
        }

        // Existing prereleases create accounts before permissions, and history only after all three stores.
        boolean historyExists = !Files.notExists(directory.resolve("updates.db"), NOFOLLOW_LINKS);
        if (historyExists || !Files.notExists(directory.resolve("permissions.db"), NOFOLLOW_LINKS))
            requireDatabase(directory.resolve("accounts.db"));
        if (historyExists) {
            requireDatabase(directory.resolve("regions.db"));
            requireDatabase(directory.resolve("permissions.db"));
        }
    }

    /** Seal only a set that has been opened and verified successfully. */
    public static void markReady(Path directory) throws IOException {
        Path state = directory.resolveSibling(STATE_FILE);
        if (Files.notExists(state, NOFOLLOW_LINKS)) Sqlite.publish(state, describe(directory));
        else verifyState(directory, state);
    }

    private static void verifyState(Path directory, Path state) throws IOException {
        byte[] expected = describe(directory);
        if (!Files.isRegularFile(state, NOFOLLOW_LINKS) || Files.size(state) != expected.length
                || !MessageDigest.isEqual(expected, Files.readAllBytes(state)))
            throw new IOException("MinezoneAuth storage does not match " + STATE_FILE);
    }

    private static byte[] describe(Path directory) throws IOException {
        for (String name : DATABASES) requireDatabase(directory.resolve(name));
        String identity = "1\n" + receipt(directory, "accounts.db") + "\n" + receipt(directory, "regions.db") + "\n";
        return identity.getBytes(StandardCharsets.US_ASCII);
    }

    private static void requireDatabase(Path path) throws IOException {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) == 0)
            throw new IOException("Established MinezoneAuth storage is missing " + path.getFileName());
    }

    private static String receipt(Path directory, String name) throws IOException {
        Path path = directory.resolve(name + ".migrated");
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) != 36)
            throw new IOException("Missing or invalid " + path.getFileName());
        String value = Files.readString(path, StandardCharsets.US_ASCII);
        try {
            if (UUID.fromString(value).toString().equals(value)) return value;
        } catch (IllegalArgumentException ignored) {
        }
        throw new IOException("Invalid migration identity in " + path.getFileName());
    }
}
