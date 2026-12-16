package com.minezone.auth.storage;

import com.google.gson.Gson;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.minezone.auth.Regions.Region;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** Stores one complete, ordered region per row. Order also defines priority for overlapping regions. */
public final class RegionStore {
    private static final Gson JSON = new Gson();
    private final Path db;

    public RegionStore(Path directory) throws IOException {
        db = directory.resolve("regions.db");
        Sqlite.migrate(db, directory.resolve("regions.json"), (connection, legacy) -> {
            List<Region> regions = legacy == null ? List.of() : readLegacy(legacy);
            try (var statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TABLE regions (
                            position INTEGER PRIMARY KEY CHECK (position >= 0),
                            payload TEXT NOT NULL
                        )
                        """);
            }
            write(connection, regions);
        });
    }

    public List<Region> load() throws IOException {
        try (var connection = openExisting()) {
            List<Region> regions = new ArrayList<>();
            for (String payload : readRows(connection)) {
                try (var reader = new JsonReader(new StringReader(payload))) {
                    regions.add(readRegion(reader));
                    expect(reader, JsonToken.END_DOCUMENT);
                }
            }
            return List.copyOf(regions);
        } catch (IllegalStateException | NumberFormatException | SQLException ex) {
            throw new IOException("Cannot read regions.db", ex);
        }
    }

    public void save(List<Region> regions) throws IOException {
        try (var connection = openExisting()) {
            connection.setAutoCommit(false);
            try {
                write(connection, regions);
                connection.commit();
            } catch (SQLException | RuntimeException ex) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    ex.addSuppressed(rollbackError);
                }
                throw ex;
            }
        } catch (SQLException | RuntimeException ex) {
            throw new IOException("Cannot save regions.db", ex);
        }
    }

    private Connection openExisting() throws IOException, SQLException {
        if (!Files.isRegularFile(db, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("regions.db is missing or is not a regular file");
        }
        return Sqlite.open(db);
    }

    private static void write(Connection connection, List<Region> regions) throws SQLException {
        List<String> expected = regions.stream().map(JSON::toJson).toList();
        try (var delete = connection.createStatement()) {
            delete.executeUpdate("DELETE FROM regions");
        }
        try (var insert = connection.prepareStatement("INSERT INTO regions(position, payload) VALUES (?, ?)")) {
            for (int position = 0; position < expected.size(); position++) {
                insert.setInt(1, position);
                insert.setString(2, expected.get(position));
                insert.addBatch();
            }
            insert.executeBatch();
        }
        if (!expected.equals(readRows(connection))) {
            throw new SQLException("Region rows differ from the saved snapshot");
        }
    }

    private static List<String> readRows(Connection connection) throws SQLException {
        var rows = new ArrayList<String>();
        try (var select = connection.createStatement();
             var result = select.executeQuery("SELECT position, payload FROM regions ORDER BY position")) {
            while (result.next()) {
                if (result.getLong(1) != rows.size()) {
                    throw new SQLException("Invalid region ordering in regions.db");
                }
                rows.add(result.getString(2));
            }
        }
        return rows;
    }

    private static List<Region> readLegacy(byte[] legacy) throws IOException {
        try (var reader = new JsonReader(new InputStreamReader(
                new ByteArrayInputStream(legacy), StandardCharsets.UTF_8.newDecoder()))) {
            var result = new ArrayList<Region>();
            reader.beginArray();
            while (reader.hasNext()) result.add(readRegion(reader));
            reader.endArray();
            expect(reader, JsonToken.END_DOCUMENT);
            return result;
        }
    }

    private static Region readRegion(JsonReader reader) throws IOException {
        String name = null;
        int color = 0xFFFF5555;
        String owner = "";
        var citizens = new ArrayList<String>();
        var points = new ArrayList<Integer>();
        var seen = new HashSet<String>();
        reader.beginObject();
        while (reader.hasNext()) {
            String field = reader.nextName();
            if (!seen.add(field)) throw new IOException("Duplicate region field at " + reader.getPath());
            switch (field) {
                case "name" -> name = readString(reader);
                case "color" -> color = readInt(reader);
                case "owner" -> owner = readString(reader);
                case "citizens" -> {
                    reader.beginArray();
                    while (reader.hasNext()) citizens.add(readString(reader));
                    reader.endArray();
                }
                case "points" -> {
                    reader.beginArray();
                    while (reader.hasNext()) points.add(readInt(reader));
                    reader.endArray();
                }
                default -> throw new IOException("Unsupported region field at " + reader.getPath());
            }
        }
        reader.endObject();
        if (name == null || !seen.contains("points") || points.size() % 2 != 0) {
            throw new IOException("Invalid region entry at " + reader.getPath());
        }
        return new Region(name, color, owner, citizens, points);
    }

    private static String readString(JsonReader reader) throws IOException {
        expect(reader, JsonToken.STRING);
        return reader.nextString();
    }

    private static int readInt(JsonReader reader) throws IOException {
        expect(reader, JsonToken.NUMBER);
        return reader.nextInt();
    }

    private static void expect(JsonReader reader, JsonToken token) throws IOException {
        if (reader.peek() != token) throw new IOException("Invalid region data at " + reader.getPath());
    }
}
