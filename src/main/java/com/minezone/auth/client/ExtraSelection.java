package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import org.apache.maven.artifact.versioning.ComparableVersion;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** A draft of the optional client mods and the dependencies their selection enables. */
final class ExtraSelection {
    private static final String CONTROLLING = "controlling";
    private static final String SEARCHABLES = "searchables";
    // Controlling 19.0.7 declares a required client dependency on Searchables [1.0.1,).
    private static final ComparableVersion MIN_SEARCHABLES = new ComparableVersion("1.0.1");
    private static final Pattern SEARCHABLES_JAR = Pattern.compile(
            "^Searchables-neoforge-1\\.21\\.1-([0-9][a-z0-9.+-]*)\\.jar$", Pattern.CASE_INSENSITIVE);

    private final Map<String, OptionalMods.Item> items = new HashMap<>();
    private final Map<String, List<String>> dependencies = new HashMap<>();
    private final Map<String, Set<String>> needs = new HashMap<>();
    private final Set<String> extraIds = new HashSet<>();
    private final Set<String> mapRoots;
    private final Set<String> mapBundle;
    private final Pack.Entry requiredSearchables;
    private final Set<String> currentFiles;
    private final Set<String> explicit = new HashSet<>();
    private final boolean compatibleSearchables;
    private final boolean automaticSearchables;
    private Set<String> selected;

    ExtraSelection(ModChoices draft, List<Pack.Entry> required, Set<String> currentFiles) {
        this(draft, required, currentFiles, draft.extraIds());
    }

    ExtraSelection(ModChoices draft, List<Pack.Entry> required, Set<String> currentFiles, Set<String> savedExtras) {
        this.currentFiles = Set.copyOf(currentFiles);
        requiredSearchables = required.stream()
                .filter(entry -> searchablesVersion(entry) != null)
                .findFirst().orElse(null);
        for (var item : draft.catalog().items()) {
            items.put(item.id(), item);
            var ids = new LinkedHashSet<>(item.requires());
            // Required archives are omitted from the graph sent with optional choices.
            if (CONTROLLING.equals(item.id())) ids.add(SEARCHABLES);
            dependencies.put(item.id(), List.copyOf(ids));
        }
        for (var item : draft.extras()) extraIds.add(item.id());
        compatibleSearchables = compatibleSearchables();
        automaticSearchables = items.containsKey(CONTROLLING)
                && !savedExtras.contains(SEARCHABLES) && !installed(SEARCHABLES);
        for (String id : items.keySet()) needs.put(id, closure(id));

        var originalMapBundle = draft.mapBundle(draft.maps());
        var roots = new HashSet<>(draft.maps());
        if (originalMapBundle.contains("jmi")) roots.add("jmi");
        mapRoots = Set.copyOf(roots);
        var fixed = new HashSet<String>();
        for (String root : mapRoots) fixed.addAll(needs.get(root));
        mapBundle = Set.copyOf(fixed);

        for (String id : draft.extraIds()) {
            if (showOption(id) && extraIds.contains(id) && !lockedByMap(id) && !unavailable(id)) explicit.add(id);
        }
        refreshSelection();
    }

    Set<String> selected() {
        return selected;
    }

    boolean hasClearableChoices() {
        return !explicit.isEmpty();
    }

    boolean showOption(String id) {
        return !SEARCHABLES.equals(id) || (!required(id) && !automaticSearchables);
    }

    long automaticDependencyBytes(String id) {
        return CONTROLLING.equals(id) && automaticSearchables && !required(SEARCHABLES) && !unavailable(id)
                ? file(SEARCHABLES).size() : 0;
    }

    boolean locked(String id) {
        return lockedByMap(id) || !requiredBy(id).isEmpty();
    }

    private boolean lockedByMap(String id) {
        return required(id) || mapBundle.contains(id);
    }

    boolean unavailable(String id) {
        if (required(id)) return false;
        var needed = needs.get(id);
        if (needed == null) return true;
        if (needed.contains(CONTROLLING) && !compatibleSearchables) return true;
        return needed.stream().anyMatch(dependency ->
                !extraIds.contains(dependency) && !mapRoots.contains(dependency) && !required(dependency));
    }

    void toggle(String id) {
        if (!extraIds.contains(id) || unavailable(id) || locked(id)) return;
        if (explicit.contains(id)) {
            // Members of a dependency cycle form one choice.
            explicit.removeIf(other -> needs.get(id).contains(other) && needs.get(other).contains(id));
        } else {
            explicit.add(id);
        }
        refreshSelection();
    }

    void selectAll(boolean enabled) {
        selectGroup(extraIds, enabled);
    }

    void selectGroup(java.util.Collection<String> ids, boolean enabled) {
        for (String id : ids) {
            if (!extraIds.contains(id) || lockedByMap(id) || unavailable(id)) continue;
            if (enabled) explicit.add(id);
            else explicit.remove(id);
        }
        refreshSelection();
    }

    List<String> requiredBy(String id) {
        var users = new TreeSet<String>();
        for (String root : mapRoots) {
            if (!root.equals(id) && needs.get(root).contains(id)) users.add(root);
        }
        for (String root : explicit) {
            if (!root.equals(id) && needs.get(root).contains(id)
                    && !(explicit.contains(id) && needs.get(id).contains(root))) users.add(root);
        }
        return List.copyOf(users);
    }

    List<String> dependencies(String id) {
        return dependencies.getOrDefault(id, List.of());
    }

    Pack.Entry file(String id) {
        if (required(id)) return requiredSearchables;
        var item = items.get(id);
        return item == null ? null : item.file();
    }

    boolean required(String id) {
        return SEARCHABLES.equals(id) && requiredSearchables != null;
    }

    boolean installed(String id) {
        var file = file(id);
        return file != null && currentFiles.contains(file.name());
    }

    private static ComparableVersion searchablesVersion(Pack.Entry file) {
        var match = SEARCHABLES_JAR.matcher(file.name());
        return match.matches() ? new ComparableVersion(match.group(1)) : null;
    }

    private boolean compatibleSearchables() {
        var offered = file(SEARCHABLES);
        if (offered == null) return false;
        var version = searchablesVersion(offered);
        // The legacy wire format carries IDs but no version range. An ID alone is insufficient.
        return version != null && version.compareTo(MIN_SEARCHABLES) >= 0;
    }

    static boolean needsReview(ModChoices choices, List<Pack.Entry> required) {
        return !choices.mapPrompt() && choices.selected().contains(CONTROLLING)
                && !new ExtraSelection(choices, required, Set.of()).selected().equals(choices.selected());
    }

    private Set<String> closure(String id) {
        var pending = new ArrayDeque<String>();
        var result = new HashSet<String>();
        pending.add(id);
        while (!pending.isEmpty()) {
            var next = pending.removeFirst();
            if (result.add(next) && !required(next)) pending.addAll(dependencies(next));
        }
        return Set.copyOf(result);
    }

    private void refreshSelection() {
        var result = new HashSet<>(mapBundle);
        for (String id : explicit) result.addAll(needs.get(id));
        result.retainAll(items.keySet());
        result.removeIf(this::required);
        selected = Set.copyOf(result);
    }
}
