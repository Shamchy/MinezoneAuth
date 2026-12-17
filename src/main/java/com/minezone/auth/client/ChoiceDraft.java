package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.Pack;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** A single reconnect can carry choices, never consent to install files. */
record ChoiceDraft(Path file, ModChoices original, ModChoices selection, List<Pack.Entry> required) {
    boolean matches(Path profile, ModChoices current, List<Pack.Entry> mandatory) {
        return file.equals(profile) && original.equals(current) && required.equals(mandatory)
                && original.catalog().equals(selection.catalog()) && !selection.prompt()
                && !ExtraSelection.needsReview(selection, mandatory);
    }

    // Mirror the consent rules of MapChoicePreferences.save without writing a trial profile.
    MapChoicePreferences.Plan preview(Predicate<String> installed) throws IOException {
        var disabled = new HashSet<>(original.extraIds());
        disabled.removeIf(id -> !installed.test(id) || !selection.canToggleExtra(id));
        disabled.addAll(original.review(file, installed).disabled());
        disabled.removeAll(selection.selected());
        boolean keepMaps = !selection.maps().isEmpty() && MapChoicePreferences.fullCatalog(selection.catalog());
        return new MapChoicePreferences.Plan(selection, keepMaps ? Set.of() : selection.deselectedMaps(),
                Set.of(), Set.copyOf(disabled));
    }

    boolean commit(MapChoicePreferences preferences, Set<String> disabled, Set<String> removals,
                   Predicate<String> installed) throws IOException {
        synchronized (preferences) {
            var current = preferences.read(file, selection.catalog(), installed);
            if (!matches(file, current.choices(), required)) return false;
            var plan = preview(installed);
            if (!disabled.equals(plan.disabled()) || !removals.equals(plan.removals())) return false;
            preferences.save(file, original, selection, false, installed);
            return true;
        }
    }
}
