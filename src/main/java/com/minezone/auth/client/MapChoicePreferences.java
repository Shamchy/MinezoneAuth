package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** The preferences file is authoritative on the next launch. Until then, login uses the old choice. */
final class MapChoicePreferences {
    private final Map<Path, Deferred> pending = new HashMap<>();

    synchronized Plan read(Path file, OptionalMods catalog, Predicate<String> installed) throws IOException {
        var deferred = pending.get(file);
        if (deferred == null) {
            var choices = ModChoices.readMaps(file, catalog, installed);
            // The selection controls which map is visible. Keep the other installed
            // bundle (and JMI) available for switching, including after relogging.
            return new Plan(choices, instant(choices, choices.maps(), installed)
                    ? Set.of() : choices.deselectedMaps());
        }
        var previous = deferred.previous();
        if (!previous.catalog().equals(catalog)) {
            // A changed catalog needs an explicit choice before it can remove any files.
            var available = catalog.resolve(ModChoices.MAP_IDS);
            var maps = previous.maps().stream().filter(available::contains)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            return new Plan(new ModChoices(catalog, maps, true, false), Set.of());
        }

        if (!previous.prompt() && instant(previous, previous.maps(), installed))
            return new Plan(previous, Set.of());

        // A deferred choice may keep the compatible, already loaded bundle without scheduling removals.
        var loaded = catalog.resolve(ModChoices.MAP_IDS).stream().filter(ModChoices.MAP_IDS::contains)
                .filter(installed).collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!ModChoices.validMaps(catalog, loaded)
                || installed.test("jmi") && catalog.resolve(ModChoices.MAP_IDS).contains("journeymap")
                        && !loaded.contains("journeymap")) {
            return new Plan(new ModChoices(catalog, previous.maps(), true, false), Set.of());
        }
        try {
            var bundle = previous.mapBundle(loaded);
            if (bundle.stream().allMatch(installed))
                return new Plan(new ModChoices(catalog, bundle, false), Set.of());
        } catch (IllegalArgumentException incompatible) {
            // An incomplete bundle has to be resolved through the map picker.
        }
        return new Plan(new ModChoices(catalog, previous.maps(), true, false), Set.of());
    }

    static boolean bothAvailable(OptionalMods catalog, Predicate<String> installed) {
        return catalog.resolve(ModChoices.MAP_IDS).containsAll(ModChoices.MAP_IDS)
                && ModChoices.MAP_IDS.stream().allMatch(installed);
    }

    static boolean instant(ModChoices choices, Set<String> maps, Predicate<String> installed) {
        return !maps.isEmpty() && ModChoices.MAP_IDS.containsAll(maps)
                && ModChoices.validMaps(choices.catalog(), maps)
                && bothAvailable(choices.catalog(), installed);
    }

    synchronized ModChoices display(Path file, ModChoices current) {
        var deferred = pending.get(file);
        if (deferred == null || !deferred.saved().catalog().equals(current.catalog())) return current;
        return deferred.saved();
    }

    synchronized void save(Path file, ModChoices current, ModChoices selection, boolean defer) throws IOException {
        selection.saveMaps(file);
        if (defer) {
            var original = pending.get(file);
            pending.put(file, new Deferred(original == null ? current : original.previous(), selection));
        } else {
            pending.remove(file);
        }
    }

    record Plan(ModChoices choices, Set<String> removals) {}

    private record Deferred(ModChoices previous, ModChoices saved) {}
}
