package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.junit.Test;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import static org.junit.Assert.assertEquals;

public class UpdateRowsTest {
    private static Pack.Entry file(String name, long size) {
        return new Pack.Entry(name, size, "0".repeat(64));
    }

    @Test public void groupsOnlyActualDownloadsAndKeepsInstallerOrderIntact() {
        var kit = file("ui-kit-1.14.0.jar", 32296141);
        var library = file("Searchables-neoforge-1.21.1-1.0.2.jar", 77326);
        var keys = file("Controlling-neoforge-1.21.1-19.0.7.jar", 77540);
        var catalog = new OptionalMods(List.of(
                new OptionalMods.Item("controlling", "Keys", keys, List.of("searchables")),
                new OptionalMods.Item("searchables", "Library", library, List.of())));
        var selected = new ModChoices(catalog, Set.of("controlling", "searchables"), false);
        var plan = List.of(kit, library, keys);
        var rows = UpdateRows.downloads(plan, selected);
        var ru = Locale.forLanguageTag("ru");
        assertEquals(List.of("optional", "Controlling", "76 КБ"), rows.get(0).metadata(ru));
        assertEquals(List.of("dependency", "Searchables", "76 KB"), rows.get(1).metadata(Locale.US));
        assertEquals(List.of("required", "MineZone UI Kit", "30,8 МБ"), rows.get(2).metadata(ru));
        assertEquals(List.of(kit, library, keys), plan);
        assertEquals(List.of(rows.getFirst()), UpdateRows.downloads(List.of(keys), selected));
        assertEquals(List.of(), UpdateRows.downloads(List.of(), selected));
    }

    @Test public void backupsRetainExactLocalNameEvenWithKnownIcon() {
        var file = new Pack.Backup("ui-kit-1.11.0.jar", 1572864, "1".repeat(64));
        assertEquals(List.of("backup", file.name(), "1.5 MB"), UpdateRows.backup(file).metadata(Locale.US));
    }
}
