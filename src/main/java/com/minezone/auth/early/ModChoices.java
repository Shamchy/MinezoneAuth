package com.minezone.auth.early;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;

/** Server-specific opt-ins. Only stable mod IDs are remembered, never the offered JAR names. */
public record ModChoices(OptionalMods catalog, Set<String> selected, boolean mapPrompt, boolean extrasPrompt) {
    public ModChoices(OptionalMods catalog, Set<String> selected, boolean prompt) {
        this(catalog, selected, prompt && hasMaps(catalog), prompt && hasExtras(catalog));
    }

    public boolean prompt() { return mapPrompt || extrasPrompt; }

    public static boolean hasMaps(OptionalMods catalog) {
        return catalog.items().stream().anyMatch(item -> MAP_IDS.contains(item.id()));
    }

    public static boolean hasExtras(OptionalMods catalog) {
        return catalog.items().stream().anyMatch(item -> !MAP_IDS.contains(item.id()));
    }

    public Set<String> maps() {
        var maps = new HashSet<>(selected);
        maps.retainAll(MAP_IDS);
        return Set.copyOf(maps);
    }

    /** Keep the full wire order for missingMask, even when only maps are exposed. */
    public Set<String> mapBundle(Set<String> maps) {
        var enabled = new HashSet<>(maps);
        if (maps.contains("journeymap") && catalog.items().stream().anyMatch(item -> item.id().equals("jmi")
                && item.requires().contains("journeymap"))) enabled.add("jmi");
        var next = catalog.resolve(enabled);
        if (!MAP_IDS.containsAll(maps) || !next.containsAll(maps) || !validMaps(catalog, next)
                || next.stream().anyMatch(id -> MAP_IDS.contains(id) && !maps.contains(id)))
            throw new IllegalArgumentException("Unavailable map combination");
        return next;
    }

    // Previous preferences meant "do not update", never permission to remove a JAR.
    private static final String MAP_CHOICE = "minezone.mapSelection.v1";
    public static final Set<String> MAP_IDS = Set.of("journeymap", "xaerominimap", "xaeroworldmap");

    public ModChoices {
        selected = Set.copyOf(selected);
    }

    /** The Xaero option covers every Xaero component offered by this server. */
    public static Set<String> xaero(OptionalMods catalog) {
        return catalog.resolve(Set.of("xaerominimap", "xaeroworldmap")).stream()
                .filter(id -> id.equals("xaerominimap") || id.equals("xaeroworldmap"))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public static boolean validMaps(OptionalMods catalog, Set<String> enabled) {
        var bundle = xaero(catalog);
        return Collections.disjoint(enabled, bundle)
                || (!enabled.contains("journeymap") && enabled.containsAll(bundle));
    }

    public static ModChoices read(Path file, OptionalMods catalog, Predicate<String> installed) throws IOException {
        return read(file, catalog, installed, false);
    }

    public static ModChoices readMaps(Path file, OptionalMods catalog, Predicate<String> installed) throws IOException {
        return read(file, catalog, installed, true);
    }

    private static Properties preferences(Path file) throws IOException {
        var known = new Properties();
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = stream.readNBytes(65537);
                if (bytes.length > 65536) throw new IOException("Oversized MineZone preferences");
                known.load(new java.io.ByteArrayInputStream(bytes));
            } catch (IllegalArgumentException corrupt) {
                known.clear();
            }
        }
        return known;
    }

    private static ModChoices read(Path file, OptionalMods catalog, Predicate<String> installed,
                                   boolean mapsOnly) throws IOException {
        var known = preferences(file);
        var chosen = new HashSet<String>();
        boolean maps = false, extras = false;
        for (var item : catalog.items()) {
            if (mapsOnly && !MAP_IDS.contains(item.id())) continue;
            boolean legacyMap = MAP_IDS.contains(item.id()) && !"true".equals(known.getProperty(MAP_CHOICE));
            String value = legacyMap ? "" : known.getProperty(item.id(), "");
            if ("true".equals(value)) chosen.add(item.id());
            else if (!"false".equals(value)) {
                if (MAP_IDS.contains(item.id())) maps = true;
                else extras = true;
                if (installed.test(item.id())) chosen.add(item.id());
            }
        }
        var resolved = catalog.resolve(chosen);
        if (mapsOnly) {
            var state = new ModChoices(catalog, chosen, maps || !validMaps(catalog, chosen), false);
            if (state.mapPrompt()) return state;
            return new ModChoices(catalog, state.mapBundle(chosen), false);
        }
        for (String id : resolved) {
            if (chosen.contains(id)) continue;
            if (MAP_IDS.contains(id)) maps = true;
            else extras = true;
        }
        return new ModChoices(catalog, resolved, maps || !validMaps(catalog, resolved), extras);
    }

    private Set<String> checkedSelection() {
        var enabled = catalog.resolve(selected);
        if (!validMaps(catalog, enabled)) throw new IllegalArgumentException("Select one map or none");
        return enabled;
    }

    public void save(Path file) throws IOException { save(file, false); }

    public void saveMaps(Path file) throws IOException { save(file, true); }

    private void save(Path file, boolean mapsOnly) throws IOException {
        var enabled = checkedSelection();
        Files.createDirectories(file.getParent());
        var temporary = Files.createTempFile(file.getParent(), "optional-", ".tmp");
        try {
            var values = new StringBuilder(MAP_CHOICE + "=true\n");
            if (mapsOnly) {
                // Retain old opt-ins for future editions without applying them now.
                var previous = preferences(file);
                for (String id : new TreeSet<>(previous.stringPropertyNames())) {
                    if (MAP_IDS.contains(id) || id.equals("jmi") || !id.matches("[a-z][a-z0-9_]{1,63}")) continue;
                    String value = previous.getProperty(id);
                    if ("true".equals(value) || "false".equals(value))
                        values.append(id).append('=').append(value).append('\n');
                }
            }
            for (var item : catalog.items()) {
                if (!mapsOnly || MAP_IDS.contains(item.id()) || item.id().equals("jmi"))
                    values.append(item.id()).append('=').append(enabled.contains(item.id())).append('\n');
            }
            Files.writeString(temporary, values, StandardCharsets.US_ASCII);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public Set<String> deselectedMaps() {
        if (prompt()) return Set.of();
        var enabled = checkedSelection();
        var removed = new HashSet<String>();
        for (var item : catalog.items())
            if (MAP_IDS.contains(item.id()) && !enabled.contains(item.id())) removed.add(item.id());
        return Set.copyOf(removed);
    }

    public List<Pack.Entry> managed(List<Pack.Entry> required) throws IOException {
        var entries = new ArrayList<>(required);
        entries.addAll(catalog.selected(checkedSelection()));
        // Reapply the normal case-insensitive name, byte and entry limits across both lists.
        return Pack.decode(Pack.encode(entries));
    }

    public BitSet missingMask(List<Pack.Entry> required, List<Pack.Entry> missing) {
        var mask = new BitSet();
        int i = 0;
        for (var entry : required) {
            if (missing.contains(entry)) mask.set(i);
            i++;
        }
        for (var item : catalog.items()) {
            if (selected.contains(item.id()) && missing.contains(item.file())) mask.set(i);
            i++;
        }
        return mask;
    }
}
