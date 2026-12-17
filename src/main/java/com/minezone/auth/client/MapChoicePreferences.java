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
            var choices = ModChoices.read(file, catalog, installed);
            // With the full catalog a map choice changes the display, even when the
            // chosen files are about to be downloaded. Only "No map" opts out.
            boolean keepMaps = !choices.maps().isEmpty() && fullCatalog(catalog);
            var review = choices.review(file, installed);
            return new Plan(choices, keepMaps ? Set.of() : choices.deselectedMaps(),
                    review.offered(), review.disabled());
        }
        var previous = deferred.previous();
        if (!previous.catalog().equals(catalog)) {
            // Rebind a pending choice to new file names/hashes. Releases alone do not
            // change consent. No removals are allowed while the decision is deferred.
            var current = ModChoices.read(file, catalog, installed);
            var review = current.review(file, installed);
            if (current.mapPrompt()) return new Plan(current, Set.of(), review.offered(), Set.of());
            if (!review.offered().isEmpty()) {
                var active = new ModChoices(catalog, previous.selected(), false, true);
                return new Plan(active, Set.of(), review.offered(), Set.of());
            }
            var offered = catalog.resolve(ModChoices.MAP_IDS);
            if (!offered.containsAll(previous.maps())) return new Plan(current, Set.of());
            previous = new ModChoices(catalog, previous.selected(), previous.mapPrompt(), false);
            pending.put(file, new Deferred(previous, current));
        }

        if (!previous.prompt() && instant(previous, previous.maps(), installed))
            return new Plan(previous, Set.of());

        // A deferred choice may keep the compatible, already loaded bundle without scheduling removals.
        var loaded = catalog.resolve(ModChoices.MAP_IDS).stream().filter(ModChoices.MAP_IDS::contains)
                .filter(installed).collect(java.util.stream.Collectors.toUnmodifiableSet());
        if (!ModChoices.validMaps(catalog, loaded)
                || installed.test("jmi") && catalog.resolve(ModChoices.MAP_IDS).contains("journeymap")
                        && !loaded.contains("journeymap")) {
            return new Plan(new ModChoices(catalog, previous.selected(), true, false), Set.of());
        }
        try {
            var bundle = previous.combine(loaded, previous.extraIds()).selected();
            if (bundle.stream().allMatch(installed))
                return new Plan(new ModChoices(catalog, bundle, false), Set.of());
        } catch (IllegalArgumentException incompatible) {
            // An incomplete bundle has to be resolved through the map picker.
        }
        return new Plan(new ModChoices(catalog, previous.selected(), true, false), Set.of());
    }

    static boolean fullCatalog(OptionalMods catalog) {
        return catalog.resolve(ModChoices.MAP_IDS).containsAll(ModChoices.MAP_IDS);
    }

    static boolean bothAvailable(OptionalMods catalog, Predicate<String> installed) {
        return fullCatalog(catalog) && ModChoices.MAP_IDS.stream().allMatch(installed);
    }

    static boolean instant(ModChoices choices, Set<String> maps, Predicate<String> installed) {
        return !maps.isEmpty() && ModChoices.MAP_IDS.containsAll(maps)
                && ModChoices.validMaps(choices.catalog(), maps)
                && fullCatalog(choices.catalog()) && maps.stream().allMatch(installed)
                // A partial inactive Xaero install must stay hidden until completed.
                && ModChoices.MAP_IDS.stream().anyMatch(id -> !maps.contains(id) && installed.test(id));
    }

    synchronized ModChoices display(Path file, ModChoices current) {
        var deferred = pending.get(file);
        if (deferred == null || !deferred.saved().catalog().equals(current.catalog())) return current;
        return deferred.saved();
    }

    synchronized void save(Path file, ModChoices current, ModChoices selection, boolean defer) throws IOException {
        save(file, current, selection, defer, id -> true);
    }

    synchronized void save(Path file, ModChoices current, ModChoices selection, boolean defer,
                           Predicate<String> installed) throws IOException {
        var disabled = new java.util.HashSet<>(current.extraIds());
        disabled.removeIf(id -> !installed.test(id) || !selection.canToggleExtra(id));
        disabled.addAll(current.review(file, installed).disabled());
        disabled.removeAll(selection.selected());
        var scheduled = pending.get(file);
        if (scheduled != null && current.extrasPrompt() && !current.mapPrompt()) {
            // A new offer during a deferral may not bring unrelated changes forward.
            var future = new java.util.HashSet<>(scheduled.saved().extraIds());
            for (var item : current.extras()) {
                String id = item.id();
                if (current.selected().contains(id) == selection.selected().contains(id)) continue;
                if (selection.selected().contains(id)) future.add(id);
                else future.remove(id);
            }
            var maps = current.maps().equals(selection.maps()) ? scheduled.saved().maps() : selection.maps();
            var saved = current.combine(maps, future);
            var pendingBackups = scheduled.saved().review(file, installed).disabled();
            disabled.addAll(pendingBackups);
            saved.save(file, disabled);
            pending.put(file, new Deferred(defer ? scheduled.previous() : selection, saved));
            return;
        }
        selection.save(file, disabled);
        if (defer) {
            var original = pending.get(file);
            pending.put(file, new Deferred(original == null ? current : original.previous(), selection));
        } else {
            pending.remove(file);
        }
    }

    record Plan(ModChoices choices, Set<String> removals, Set<String> newIds, Set<String> disabled) {
        Plan(ModChoices choices, Set<String> removals) { this(choices, removals, Set.of(), Set.of()); }
    }

    private record Deferred(ModChoices previous, ModChoices saved) {}
}
