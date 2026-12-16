package com.minezone.auth.storage;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/** An account row keeps the complete document, including fields unknown to this release. */
public final class AccountStore {
    public record Account(String salt, String hash, String secret2fa, String lastIp, long lastAuth,
                          String adminEpoch2fa) {
        public Account(String salt, String hash, String secret2fa, String lastIp, long lastAuth) {
            this(salt, hash, secret2fa, lastIp, lastAuth, null);
        }

        public boolean hasAdminVerification(String currentEpoch) {
            return secret2fa != null && currentEpoch != null && currentEpoch.equals(adminEpoch2fa);
        }

        @Override public String toString() {
            return "Account[redacted]";
        }
    }

    private final Path database;

    public AccountStore(Path directory) throws IOException {
        database = directory.resolve("accounts.db");
        Sqlite.migrate(database, directory.resolve("accounts.json"), AccountStore::importLegacy);
    }

    public Map<String, Account> load() throws IOException {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            var rows = readRows(connection);
            verifyCount(connection, rows.size());
            var result = new LinkedHashMap<String, Account>();
            for (var entry : rows.entrySet()) {
                result.put(entry.getKey(), account(object(read(entry.getValue()))));
            }
            connection.commit();
            return result;
        } catch (SQLException failure) {
            throw new IOException("Cannot read the SQLite account store", failure);
        } catch (RuntimeException failure) {
            throw invalidAccountFile();
        }
    }

    public void save(String name, Account account) throws IOException {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try {
                JsonObject original = existing(connection, name);
                var document = original == null ? new JsonObject() : original;
                document.addProperty("salt", account.salt());
                document.addProperty("hash", account.hash());
                document.addProperty("secret2fa", account.secret2fa());
                document.addProperty("lastIp", account.lastIp());
                document.addProperty("lastAuth", account.lastAuth());
                document.addProperty("adminEpoch2fa", account.adminEpoch2fa());
                try (var statement = connection.prepareStatement("""
                        INSERT INTO accounts (nickname, document) VALUES (?, ?)
                        ON CONFLICT(nickname) DO UPDATE SET document = excluded.document
                        """)) {
                    statement.setString(1, name);
                    statement.setString(2, document.toString());
                    if (statement.executeUpdate() != 1) throw new SQLException("Account row was not saved");
                }
                if (original == null) changeCount(connection, 1);
                connection.commit();
            } catch (SQLException | IOException failure) {
                rollback(connection, failure);
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IOException("Cannot save the SQLite account row", failure);
        } catch (RuntimeException failure) {
            throw invalidAccountFile();
        }
    }

    public void delete(String name) throws IOException {
        try (var connection = connect()) {
            connection.setAutoCommit(false);
            try (var statement = connection.prepareStatement("DELETE FROM accounts WHERE nickname = ?")) {
                statement.setString(1, name);
                if (statement.executeUpdate() != 0) changeCount(connection, -1);
                connection.commit();
            } catch (SQLException failure) {
                rollback(connection, failure);
                throw failure;
            }
        } catch (SQLException failure) {
            throw new IOException("Cannot delete the SQLite account row", failure);
        }
    }

    private Connection connect() throws IOException, SQLException {
        if (!Files.isRegularFile(database, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("SQLite account store is missing");
        }
        return Sqlite.open(database);
    }

    private static void importLegacy(Connection connection, byte[] bytes) throws IOException, SQLException {
        var documents = new LinkedHashMap<String, String>();
        if (bytes != null) {
            try {
                var json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                for (var entry : object(read(json)).entrySet()) {
                    if (entry.getKey().isEmpty()) throw invalidAccountFile();
                    var document = object(entry.getValue());
                    account(document);
                    documents.put(entry.getKey(), document.toString());
                }
            } catch (RuntimeException failure) {
                throw invalidAccountFile();
            }
        }

        try (var schema = connection.createStatement()) {
            schema.executeUpdate("""
                    CREATE TABLE accounts (
                        nickname TEXT NOT NULL COLLATE BINARY PRIMARY KEY,
                        document TEXT NOT NULL
                    )
                    """);
            schema.executeUpdate("""
                    CREATE TABLE account_metadata (
                        id INTEGER PRIMARY KEY CHECK(id = 1),
                        account_count INTEGER NOT NULL CHECK(account_count >= 0)
                    )
                    """);
            schema.executeUpdate("INSERT INTO account_metadata (id, account_count) VALUES (1, 0)");
        }
        try (var insert = connection.prepareStatement("INSERT INTO accounts (nickname, document) VALUES (?, ?)")) {
            for (var entry : documents.entrySet()) {
                insert.setString(1, entry.getKey());
                insert.setString(2, entry.getValue());
                insert.addBatch();
            }
            insert.executeBatch();
        }
        changeCount(connection, documents.size());
        if (!documents.equals(readRows(connection))) throw new IOException("Account migration readback mismatch");
        verifyCount(connection, documents.size());
    }

    private static void changeCount(Connection connection, int delta) throws SQLException {
        try (var statement = connection.prepareStatement(
                "UPDATE account_metadata SET account_count = account_count + ? WHERE id = 1")) {
            statement.setInt(1, delta);
            if (statement.executeUpdate() != 1) throw new SQLException("Account count metadata is missing");
        }
    }

    private static void verifyCount(Connection connection, int count) throws SQLException, IOException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT account_count FROM account_metadata WHERE id = 1")) {
            if (!rows.next() || rows.getLong(1) != count) throw new IOException("Account store row count mismatch");
        }
    }

    private static Map<String, String> readRows(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT nickname, document FROM accounts")) {
            var documents = new LinkedHashMap<String, String>();
            while (rows.next()) documents.put(rows.getString(1), rows.getString(2));
            return documents;
        }
    }

    private static JsonObject existing(Connection connection, String name) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("SELECT document FROM accounts WHERE nickname = ?")) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                return result.next() ? object(read(result.getString(1))) : null;
            }
        }
    }

    private static void rollback(Connection connection, Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    private static Account account(JsonObject document) throws IOException {
        String salt = string(document, "salt");
        String hash = string(document, "hash");
        if (salt == null || salt.isEmpty() || hash == null || hash.isEmpty()) throw invalidAccountFile();
        var lastAuth = document.get("lastAuth");
        long time = 0;
        if (lastAuth != null && !lastAuth.isJsonNull()) {
            if (!lastAuth.isJsonPrimitive() || !lastAuth.getAsJsonPrimitive().isNumber()) throw invalidAccountFile();
            time = lastAuth.getAsBigDecimal().longValueExact();
        }
        return new Account(salt, hash, string(document, "secret2fa"), string(document, "lastIp"), time, string(document, "adminEpoch2fa"));
    }

    private static String string(JsonObject document, String field) throws IOException {
        var value = document.get(field);
        if (value == null || value.isJsonNull()) return null;
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw invalidAccountFile();
        return value.getAsString();
    }

    private static JsonObject object(JsonElement value) throws IOException {
        if (!value.isJsonObject()) throw invalidAccountFile();
        return value.getAsJsonObject();
    }

    private static JsonElement read(String json) throws IOException {
        try (var reader = new JsonReader(new StringReader(json))) {
            reader.setLenient(false);
            JsonElement value = readValue(reader, 0);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw invalidAccountFile();
            return value;
        } catch (IOException | RuntimeException failure) {
            // Parser exceptions may include fragments of credentials.
            throw invalidAccountFile();
        }
    }

    private static JsonElement readValue(JsonReader reader, int depth) throws IOException {
        if (depth > 128) throw invalidAccountFile();
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                var object = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.has(name)) throw invalidAccountFile();
                    object.add(name, readValue(reader, depth + 1));
                }
                reader.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                var array = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) array.add(readValue(reader, depth + 1));
                reader.endArray();
                yield array;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> new JsonPrimitive(new BigDecimal(reader.nextString()));
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> {
                reader.nextNull();
                yield JsonNull.INSTANCE;
            }
            default -> throw invalidAccountFile();
        };
    }

    private static IOException invalidAccountFile() {
        return new IOException("Invalid MinezoneAuth account document");
    }
}
