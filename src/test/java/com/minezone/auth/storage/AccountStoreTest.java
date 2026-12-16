package com.minezone.auth.storage;

import com.google.gson.JsonParser;
import com.minezone.auth.CryptoUtil;
import com.minezone.auth.storage.AccountStore.Account;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.Assert.*;

public final class AccountStoreTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void preservesCredentialsSessionCaseAndExtraFields() throws Exception {
        Path directory = temporary.newFolder().toPath();
        Path legacy = directory.resolve("accounts.json");
        String salt = CryptoUtil.generateSalt();
        String hash = CryptoUtil.hash("test-player-password", salt);
        String secret = CryptoUtil.generateTotpSecret();
        long lastAuth = 1_798_000_000_000L;
        Files.writeString(legacy, """
                {
                    "Player": {"salt":"%s","hash":"%s","secret2fa":"%s","lastIp":"192.0.2.1",
                               "lastAuth":%d,"extra":{"values":[1,2,null],"name":"тест"}},
                    "player": {"salt":"%s","hash":"%s"}
                }
                """.formatted(salt, hash, secret, lastAuth, salt, hash));
        byte[] source = Files.readAllBytes(legacy);

        var store = new AccountStore(directory);
        var accounts = store.load();
        assertEquals(Set.of("Player", "player"), accounts.keySet());
        var migrated = accounts.get("Player");
        assertEquals(new Account(salt, hash, secret, "192.0.2.1", lastAuth), migrated);
        assertTrue(CryptoUtil.verify("test-player-password", migrated.salt(), migrated.hash()));
        assertEquals(new Account(salt, hash, null, null, 0), accounts.get("player"));

        store.save("Player", new Account(salt, hash, secret, "192.0.2.2", lastAuth + 123));
        store.delete("player");
        var restarted = new AccountStore(directory).load();
        assertEquals(Set.of("Player"), restarted.keySet());
        assertEquals(new Account(salt, hash, secret, "192.0.2.2", lastAuth + 123), restarted.get("Player"));
        assertArrayEquals(source, Files.readAllBytes(legacy));

        try (var connection = Sqlite.open(directory.resolve("accounts.db"));
             var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT document FROM accounts")) {
            assertTrue(rows.next());
            var document = JsonParser.parseString(rows.getString(1)).getAsJsonObject();
            assertEquals(JsonParser.parseString("{\"values\":[1,2,null],\"name\":\"тест\"}"),
                    document.get("extra"));
            assertFalse(rows.next());
        }
    }

    @Test
    public void malformedAndDuplicateDocumentsRefuseMigration() throws Exception {
        for (String invalid : new String[] {
                "null", "", "{\"Player\":null}", "{\"Player\":{\"salt\":\"s\",\"hash\":false}}",
                "{\"Player\":{\"salt\":\"s\",\"hash\":\"h\",\"hash\":\"h2\"}}",
                "{\"Player\":{\"salt\":\"s\",\"hash\":\"h\"},\"Player\":{\"salt\":\"s2\",\"hash\":\"h2\"}}",
                "{\"Player\":{\"salt\":\"s\",\"hash\":\"h\",\"lastAuth\":9223372036854775808}}",
                "{}\n{}", "{\"Player\":{\"salt\":\"s\",\"hash\":\"h\""
        }) {
            Path directory = temporary.newFolder().toPath();
            Path legacy = directory.resolve("accounts.json");
            Files.writeString(legacy, invalid);

            assertThrows(IOException.class, () -> new AccountStore(directory));
            assertEquals(invalid, Files.readString(legacy));
        }
    }

    @Test
    public void metadataAndAccountRowsCommitTogether() throws Exception {
        Path directory = temporary.newFolder().toPath();
        Path database = directory.resolve("accounts.db");
        var store = new AccountStore(directory);
        var account = new Account("test-salt", "test-hash", null, "192.0.2.3", 42);
        store.save("Owner", account);
        try (var connection = Sqlite.open(database); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    CREATE TRIGGER reject_count BEFORE UPDATE ON account_metadata
                    BEGIN SELECT RAISE(ABORT, 'test count failure'); END
                    """);
        }

        assertThrows(IOException.class, () -> store.save("NewPlayer", account));
        assertThrows(IOException.class, () -> store.delete("Owner"));
        assertEquals(Set.of("Owner"), store.load().keySet());
        assertEquals(account, store.load().get("Owner"));
    }

    @Test
    public void missingRowsCannotBecomeAnEmptyAccountStore() throws Exception {
        Path directory = temporary.newFolder().toPath();
        Path database = directory.resolve("accounts.db");
        var store = new AccountStore(directory);
        store.save("Owner", new Account("test-salt", "test-hash", null, null, 0));
        try (var connection = Sqlite.open(database); var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM accounts");
        }
        assertThrows(IOException.class, () -> new AccountStore(directory).load());
    }
}
