package com.minezone.auth.early;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;

/** Only an unambiguous top-level NeoForge mod may claim another file. */
public final class ModInventory {
    private static final String METADATA = "META-INF/neoforge.mods.toml";
    private static final int LIMIT = 256 * 1024;
    private static final String JOURNEYMAP = "journeymap";
    private static final String JMI = "jmi";
    private static final Set<String> MAP_IDS = Set.of(JOURNEYMAP, "xaerominimap", "xaeroworldmap");

    private ModInventory() {}

    public static final class RequiredMapException extends IOException {
        public final String mapId;
        RequiredMapException(Path jar, String mapId) {
            super(jar.getFileName() + " requires " + mapId);
            this.mapId = mapId;
        }
    }

    record Metadata(String id, String version) {}

    static String id(Path path) {
        Metadata metadata = metadata(path);
        return metadata == null ? null : metadata.id();
    }

    static Metadata metadata(Path path) {
        return metadata(descriptor(path));
    }

    private static Metadata metadata(UnmodifiableConfig descriptor) {
        if (descriptor == null) return null;
        Object mods = descriptor.get("mods");
        if (!(mods instanceof List<?> list) || list.size() != 1 ||
                !(list.getFirst() instanceof UnmodifiableConfig mod)) return null;
        Object value = mod.get("modId");
        if (!(value instanceof String id) || !id.matches("[a-z][a-z0-9_]{1,63}")) return null;
        Object version = mod.get("version");
        return new Metadata(id, version instanceof String s ? s : null);
    }

    private static UnmodifiableConfig descriptor(Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (ZipFile jar = new ZipFile(path.toFile())) {
            var descriptor = jar.getEntry(METADATA);
            if (descriptor == null || descriptor.getSize() > LIMIT ||
                    jar.stream().filter(e -> METADATA.equals(e.getName())).limit(2).count() != 1) return null;
            try (var in = jar.getInputStream(descriptor)) {
                byte[] data = in.readNBytes(LIMIT + 1);
                if (data.length > LIMIT) return null;
                return new TomlParser().parse(new String(data, StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    /** Only explicit choices for known maps may cause this kind of backup. */
    public static List<Pack.Backup> mapRemovals(Path mods, Set<String> ids) throws IOException {
        if (!MAP_IDS.containsAll(ids)) throw new IllegalArgumentException("Only map mods may be deselected");
        if (ids.isEmpty()) return List.of();
        return mapRemovals(localJars(mods), ids);
    }

    private static List<Path> localJars(Path mods) throws IOException {
        try (var paths = Files.list(mods)) {
            return paths.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted().toList();
        }
    }

    private static List<Pack.Backup> mapRemovals(List<Path> jars, Set<String> ids) throws IOException {
        List<Pack.Backup> removals = new ArrayList<>();
        for (Path jar : jars) {
            if (Files.isSymbolicLink(jar) && Files.isRegularFile(jar)) {
                // NeoForge loads linked mods too. Inspect metadata only, never move a linked file.
                checkMapDependencies(jar, ids);
                continue;
            }
            var config = descriptor(jar);
            String map = removalMap(metadata(config), config);
            if (map == null || !ids.contains(map)) continue;
            if (!Pack.safeBackupName(jar.getFileName().toString()))
                throw new IOException("Cannot safely back up " + jar.getFileName());
            removals.add(snapshot(jar));
        }
        return List.copyOf(removals);
    }

    private static String removalMap(Metadata metadata, UnmodifiableConfig config) {
        if (metadata == null) return null;
        String id = metadata.id();
        if (MAP_IDS.contains(id)) return id;
        // Only this identified addon follows the map. Other dependents must stay installed.
        if (JMI.equals(id) && config.get(List.of("dependencies", JMI)) instanceof List<?> dependencies) {
            for (var dependency : dependencies) {
                if (JOURNEYMAP.equals(requiredClientMod(dependency))) return JOURNEYMAP;
            }
        }
        return null;
    }

    static void validateMapRemovals(Path mods, List<Pack.Backup> removals, List<Pack.Backup> duplicates,
                                    List<Pack.Entry> keep, List<Pack.Entry> files, Path stage) throws IOException {
        if (removals.isEmpty()) return;
        Set<String> maps = new HashSet<>();
        Set<String> removedIds = new HashSet<>();
        Set<String> leaving = new HashSet<>();
        for (var duplicate : duplicates) leaving.add(duplicate.name());
        for (var removal : removals) {
            var config = descriptor(mods.resolve(removal.name()));
            var metadata = metadata(config);
            String map = removalMap(metadata, config);
            if (map == null || !leaving.add(removal.name()))
                throw new IOException("Conflicting map backup: " + removal.name());
            maps.add(map);
            removedIds.add(metadata.id());
        }
        var local = localJars(mods);
        if (!new HashSet<>(mapRemovals(local, maps)).equals(new HashSet<>(removals)))
            throw new IOException("Map files changed before installation");
        removedIds.addAll(maps);
        // Check the final profile, including downloads replacing an old mod with different dependencies.
        for (var jar : local) {
            if (!leaving.contains(jar.getFileName().toString())) checkMapDependencies(jar, removedIds);
        }
        for (var file : files) checkMapDependencies(stage.resolve(file.name()), removedIds);
        for (var file : keep) checkMapKept(mods.resolve(file.name()), removedIds);
    }

    private static void checkMapKept(Path jar, Set<String> removedIds) throws IOException {
        String id = id(jar);
        if (id != null && removedIds.contains(id))
            throw new IOException("Map backup conflicts with the update manifest: " + jar.getFileName());
    }

    private static void checkMapDependencies(Path jar, Set<String> removedIds) throws IOException {
        var config = descriptor(Files.isSymbolicLink(jar) ? jar.toRealPath() : jar);
        if (config == null) return;
        var metadata = metadata(config);
        if (metadata != null && removedIds.contains(metadata.id()))
            throw new IOException("Map backup conflicts with the update manifest: " + jar.getFileName());
        Object dependencies = config.get("dependencies");
        if (!(dependencies instanceof UnmodifiableConfig groups)) return;
        for (Object group : groups.valueMap().values()) {
            if (!(group instanceof List<?> entries)) continue;
            for (Object entry : entries) {
                String required = requiredClientMod(entry);
                if (required != null && removedIds.contains(required))
                    throw new RequiredMapException(jar, required);
            }
        }
    }

    private static String requiredClientMod(Object entry) {
        if (!(entry instanceof UnmodifiableConfig dependency)) return null;
        Object side = dependency.get("side");
        if (side instanceof String scope && "SERVER".equalsIgnoreCase(scope)) return null;
        Object id = dependency.get("modId");
        Object type = dependency.get("type");
        if (id instanceof String required &&
                ((type instanceof String kind && "required".equalsIgnoreCase(kind))
                        || Boolean.TRUE.equals(dependency.get("mandatory")))) return required;
        return null;
    }

    /** Before download only exact local matches are authoritative. After download include staged JARs. */
    public static List<Pack.Backup> backups(Path mods, List<Pack.Entry> index,
                                           List<Pack.Entry> downloads, Path stage) throws IOException {
        return backups(mods, index, downloads, stage, null);
    }

    static List<Pack.Backup> backups(Path mods, List<Pack.Entry> index, List<Pack.Entry> downloads,
                                     Path stage, List<Pack.Backup> planned) throws IOException {
        if (index.isEmpty()) return List.of();
        Map<String, Path> localFiles = new LinkedHashMap<>();
        try (var paths = Files.list(mods)) {
            for (Path local : paths.sorted().toList()) {
                localFiles.put(local.getFileName().toString(), local);
            }
        }
        Set<String> managed = new HashSet<>();
        Set<String> names = new HashSet<>();
        List<Pack.Backup> move = new ArrayList<>();
        for (var entry : index) {
            Path local = actualPath(mods.resolve(entry.name()), localFiles);
            names.add(local.getFileName().toString());
            boolean replace = downloads.contains(entry);
            if (replace && stage == null) continue;
            Path canonical = replace ? stage.resolve(entry.name()) : local;
            String mod = id(canonical);
            if (mod != null && !managed.add(mod))
                throw new IOException("Multiple manifest entries for " + mod);
            if (replace && Files.exists(local, LinkOption.NOFOLLOW_LINKS)) {
                if (mod == null || !mod.equals(id(local)))
                    throw new IOException("Cannot safely replace " + entry.name());
                var existing = snapshot(local);
                if (planned != null && !planned.contains(existing))
                    throw new IOException("New or changed file at installation target: "+entry.name());
                move.add(existing);
            }
        }
        if (!managed.isEmpty()) {
            for (var file : localFiles.entrySet()) {
                if (names.contains(file.getKey()) || !Pack.safeBackupName(file.getKey())) continue;
                Path local = file.getValue();
                String mod = id(local);
                if (mod != null && managed.contains(mod)) move.add(snapshot(local));
            }
        }
        return List.copyOf(move);
    }

    private static Path actualPath(Path expected, Map<String, Path> localFiles) throws IOException {
        String name = expected.getFileName().toString();
        if (localFiles.containsKey(name) || !Files.isRegularFile(expected, LinkOption.NOFOLLOW_LINKS))
            return expected;
        // Case-insensitive filesystems may resolve a differently spelled filename to the target.
        // Prefer the listed spelling in the backup, while preserving distinct case aliases on Linux.
        for (var file : localFiles.entrySet()) {
            if (file.getKey().equalsIgnoreCase(name) &&
                    Files.isRegularFile(file.getValue(), LinkOption.NOFOLLOW_LINKS) &&
                    Files.isSameFile(expected, file.getValue())) return file.getValue();
        }
        return expected;
    }

    private static Pack.Backup snapshot(Path file) throws IOException {
        return new Pack.Backup(file.getFileName().toString(), Files.size(file), Pack.hash(file));
    }
}
