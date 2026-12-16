package com.minezone.auth.storage;

import com.minezone.auth.Regions.Region;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class RegionStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void migratesFieldsAndPriorityAndDoesNotReimportAfterUpdates() throws IOException {
        Path directory = temp.newFolder().toPath();
        Path legacy = directory.resolve("regions.json");
        Files.writeString(legacy, """
                [
                  {"name":"Север 🌲","color":-16711936,"owner":"Игрок","citizens":["Builder","miner","Builder"],
                   "points":[-11,-9,10,-9,10,20]},
                  {"name":"Север 🌲","points":[0,0,20,0,20,30]}
                ]
                """);
        byte[] source = Files.readAllBytes(legacy);
        var store = new RegionStore(directory);
        var migrated = store.load();
        assertEquals(2, migrated.size());
        assertRegion(migrated.getFirst(), "Север 🌲", -16711936, "Игрок",
                List.of("Builder", "miner", "Builder"), List.of(-11, -9, 10, -9, 10, 20));
        assertRegion(migrated.getLast(), "Север 🌲", 0xFFFF5555, "",
                List.of(), List.of(0, 0, 20, 0, 20, 30));
        assertArrayEquals(source, Files.readAllBytes(legacy));

        store.save(List.of(new Region("Новая граница", 0xFF112233, "Builder", List.of("miner"),
                List.of(-3, -9, 9, -9, 9, 90))));
        var reopened = new RegionStore(directory).load();
        assertEquals(1, reopened.size());
        assertRegion(reopened.getFirst(), "Новая граница", 0xFF112233, "Builder",
                List.of("miner"), List.of(-3, -9, 9, -9, 9, 90));
        assertArrayEquals(source, Files.readAllBytes(legacy));
    }

    @Test
    public void malformedObjectOrTrailingDataStopsMigration() throws IOException {
        for (String invalid : List.of(
                "null", "[] []", "{}", "[null]", "[{}]",
                "[{\"name\":\"A\", \"points\":[1,2,3]}]",
                "[{\"name\":\"A\", \"points\":[1,2147483648]}]",
                "[{\"name\":\"A\", \"points\":[], \"owner\": null}]",
                "[{\"name\":\"A\", \"points\":[], \"name\":\"B\"}]",
                "[{\"name\":\"A\", \"points\":[], \"unsupported\":42}]")) {
            Path directory = temp.newFolder().toPath();
            Path legacy = directory.resolve("regions.json");
            Files.writeString(legacy, invalid);
            assertThrows("Expected invalid regions.json to stop startup", IOException.class,
                    () -> new RegionStore(directory));
            assertEquals(invalid, Files.readString(legacy));
        }
    }

    @Test
    public void aFailedWriteOrDifferentReadbackKeepsPreviousSnapshot() throws Exception {
        Path directory = temp.newFolder().toPath();
        var store = new RegionStore(directory);
        Region saved = new Region("Before", 0xFFAABBCC, "owner", List.of(), List.of(0, 0, 0, 10, 10, 10));
        Region replacement = new Region("After", 0xFFDDEEFF, "owner", List.of(), List.of(0, 0, 10, 0, 10, 10));
        store.save(List.of(saved));
        Path db = directory.resolve("regions.db");
        try (var connection = Sqlite.open(db); var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER reject_region BEFORE INSERT ON regions
                    BEGIN SELECT RAISE(ABORT, 'test write failure'); END
                    """);
        }
        assertThrows(IOException.class, () -> store.save(List.of(replacement)));
        assertEquals("Before", store.load().getFirst().name);

        try (var connection = Sqlite.open(db); var statement = connection.createStatement()) {
            statement.execute("DROP TRIGGER reject_region");
            statement.execute("""
                    CREATE TRIGGER truncate_region AFTER INSERT ON regions
                    BEGIN UPDATE regions SET payload = '{}' WHERE position = new.position; END
                    """);
        }
        assertThrows(IOException.class, () -> store.save(List.of(replacement)));
        assertEquals("Before", new RegionStore(directory).load().getFirst().name);
    }

    @Test
    public void invalidDatabaseStopsLoadAndMissingDatabaseStopsSave() throws Exception {
        Path directory = temp.newFolder().toPath();
        var store = new RegionStore(directory);
        Path db = directory.resolve("regions.db");
        try (var connection = Sqlite.open(db); var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO regions(position, payload) VALUES (0, '{}')");
        }
        assertThrows(IOException.class, store::load);

        assertTrue(Files.deleteIfExists(db));
        assertThrows(IOException.class, () -> store.save(List.of()));
        assertFalse(Files.exists(db));
    }

    private static void assertRegion(Region region, String name, int color, String owner,
                                     List<String> citizens, List<Integer> points) {
        assertEquals(name, region.name);
        assertEquals(color, region.color);
        assertEquals(owner, region.owner);
        assertEquals(citizens, region.citizens);
        assertEquals(points, region.points);
    }
}
