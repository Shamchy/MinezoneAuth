package com.minezone.auth.client;

import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.ModInventory;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

final class BackupPlan {
    private static final String SEARCHABLES = "searchables";
    private static final Pattern SEARCHABLES_JAR = Pattern.compile(
            "Searchables-neoforge-1\\.21\\.1-[0-9][a-z0-9.+-]*\\.jar", Pattern.CASE_INSENSITIVE);

    private BackupPlan() {}

    static List<Pack.Backup> preview(Path mods, List<Pack.Entry> manifest, List<Pack.Entry> files,
                                    OptionalMods catalog) throws IOException {
        if (!manifest.containsAll(files)) throw new IOException("Unknown download");
        Map<String, Pack.Backup> expected = new LinkedHashMap<>();
        for (var backup : ModInventory.backups(mods, manifest, files, null)) add(expected, backup);
        if (files.isEmpty()) return List.copyOf(expected.values());

        List<Path> local;
        try (var paths = Files.list(mods)) {
            local = paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).sorted().toList();
        }
        Set<String> targets = new HashSet<>();
        Set<Pack.Entry> downloads = Set.copyOf(files);
        for (var entry : manifest) {
            Path target = existingTarget(mods.resolve(entry.name()), local);
            if (target == null) continue;
            String name = target.getFileName().toString();
            targets.add(name);
            if (downloads.contains(entry)) {
                long size = Files.size(target);
                if (size == 0) throw new IOException("Cannot safely replace " + name);
                add(expected, new Pack.Backup(name, size, Pack.hash(target)));
            }
        }

        Set<String> ids = new HashSet<>();
        for (var item : catalog.items()) {
            if (downloads.contains(item.file()) && !ModChoices.MAP_IDS.contains(item.id()) && !"jmi".equals(item.id()))
                ids.add(item.id());
        }
        addAliases(mods, catalog, ids, targets, expected);
        var required = catalog.required(files).stream()
                .filter(entry -> SEARCHABLES_JAR.matcher(entry.name()).matches()).toList();
        if (required.size() == 1 && catalog.items().stream().noneMatch(item -> SEARCHABLES.equals(item.id()))) {
            var item = new OptionalMods.Item(SEARCHABLES, "Searchables", required.getFirst(), List.of());
            addAliases(mods, new OptionalMods(List.of(item)), Set.of(SEARCHABLES), targets, expected);
        }
        return List.copyOf(expected.values());
    }

    private static void addAliases(Path mods, OptionalMods catalog, Set<String> ids, Set<String> targets,
                                   Map<String, Pack.Backup> expected) throws IOException {
        List<Pack.Backup> aliases;
        try {
            aliases = ModInventory.optionalRemovals(mods, catalog, ids);
        } catch (IOException | IllegalArgumentException unknown) {
            // This scan is conservative about links and bundled mods. The downloaded plan is authoritative.
            return;
        }
        for (var backup : aliases) {
            if (!targets.contains(backup.name())) add(expected, backup);
        }
    }

    private static Path existingTarget(Path target, List<Path> local) throws IOException {
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) return null;
        for (var path : local) {
            if (path.getFileName().toString().equals(target.getFileName().toString())) return path;
        }
        for (var path : local) {
            if (path.getFileName().toString().equalsIgnoreCase(target.getFileName().toString())
                    && Files.isSameFile(path, target)) return path;
        }
        throw new IOException("Installation target changed: " + target.getFileName());
    }

    private static void add(Map<String, Pack.Backup> plan, Pack.Backup backup) throws IOException {
        Pack.Backup previous = plan.putIfAbsent(backup.name(), backup);
        if (previous != null && !previous.equals(backup))
            throw new IOException("Backup file changed: " + backup.name());
    }

    static boolean same(List<Pack.Backup> expected, List<Pack.Backup> actual) {
        if (expected.size() != actual.size()) return false;
        Map<String, Pack.Backup> remaining = new LinkedHashMap<>();
        for (var entry : expected) {
            if (remaining.putIfAbsent(entry.name(), entry) != null) return false;
        }
        for (var entry : actual) {
            if (!entry.equals(remaining.remove(entry.name()))) return false;
        }
        return remaining.isEmpty();
    }
}
