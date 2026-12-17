package com.minezone.auth.early;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;

/** Only an unambiguous top-level NeoForge mod may claim another file. */
public final class ModInventory {
    private static final String METADATA = "META-INF/neoforge.mods.toml";
    private static final String EMBEDDED_METADATA = "META-INF/jarjar/metadata.json";
    private static final int LIMIT = 256 * 1024;
    private static final long EMBEDDED_LIMIT = 128 * 1024 * 1024;
    private static final String JOURNEYMAP = "journeymap";
    private static final String JMI = "jmi";
    private static final Set<String> MAP_IDS = Set.of(JOURNEYMAP, "xaerominimap", "xaeroworldmap");
    static final Set<String> REQUIRED_IDS = Set.of("minezoneauth", "minezone_ui_kit",
            "customtabcompiler", "structurizepacksync", "journeymap_waypoint_sync", "minezone_admin_panel");

    private ModInventory() {}

    public static final class RequiredMapException extends IOException {
        public final String mapId;
        RequiredMapException(Path jar, String mapId) {
            super(jar.getFileName() + " requires " + mapId);
            this.mapId = mapId;
        }
    }

    public static final class RequiredOptionalModException extends IOException {
        public final String modId;
        RequiredOptionalModException(Path jar, String modId) {
            super(jar.getFileName() + " requires " + modId);
            this.modId = modId;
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

    static UnmodifiableConfig descriptor(Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (ZipFile jar = new ZipFile(path.toFile())) {
            var descriptor = jar.getEntry(METADATA);
            if (descriptor == null || descriptor.getSize() > LIMIT ||
                    jar.stream().filter(e -> METADATA.equals(e.getName())).limit(2).count() != 1) return null;
            try (var in = jar.getInputStream(descriptor)) {
                return parseDescriptor(in);
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static UnmodifiableConfig parseDescriptor(InputStream in) throws IOException {
        byte[] data = in.readNBytes(LIMIT + 1);
        if (data.length > LIMIT) throw new IOException("Oversized mod descriptor");
        return new TomlParser().parse(new String(data, StandardCharsets.UTF_8));
    }

    /** Only explicit choices for known maps may cause this kind of backup. */
    public static List<Pack.Backup> mapRemovals(Path mods, Set<String> ids) throws IOException {
        if (!MAP_IDS.containsAll(ids)) throw new IllegalArgumentException("Only map mods may be deselected");
        if (ids.isEmpty()) return List.of();
        return mapRemovals(localJars(mods), ids);
    }

    /** Only installed copies of extras explicitly disabled in this catalog are eligible. */
    public static List<Pack.Backup> optionalRemovals(Path mods, OptionalMods catalog,
                                                     Set<String> explicitlyDisabledExtras) throws IOException {
        if (explicitlyDisabledExtras.isEmpty()) return List.of();
        var exact = new HashSet<Pack.Backup>();
        var ids = new HashSet<String>();
        for (var item : catalog.items()) {
            if (isOptionalExtra(item.id()) && explicitlyDisabledExtras.contains(item.id())) {
                ids.add(item.id());
                var file = item.file();
                exact.add(new Pack.Backup(file.name(), file.size(), file.hash()));
            }
        }
        if (!ids.containsAll(explicitlyDisabledExtras))
            throw new IllegalArgumentException("Only catalog extras may be deselected");
        return optionalRemovals(localJars(mods), ids, exact);
    }

    /** Keep any disabled extra still required in the installed client profile. */
    public static List<Pack.Backup> optionalChoiceBackups(Path mods, OptionalMods catalog,
                                                         Set<String> disabledExtras,
                                                         List<Pack.Backup> mapBackups) throws IOException {
        List<Pack.Backup> candidates = optionalRemovals(mods, catalog, disabledExtras);
        if (candidates.isEmpty()) return candidates;
        Map<Pack.Backup, String> ids = new LinkedHashMap<>();
        for (var backup : candidates) ids.put(backup, id(mods.resolve(backup.name())));
        // Use the installer's dependency check. Keeping one extra can make another
        // necessary too, so recheck until no retained mod depends on a backup.
        while (!ids.isEmpty()) {
            try {
                validateRemovals(mods, List.copyOf(ids.keySet()), mapBackups, List.of(), List.of(), mods);
                break;
            } catch (RequiredOptionalModException needed) {
                if (!ids.values().removeIf(needed.modId::equals)) throw needed;
            }
        }
        return List.copyOf(ids.keySet());
    }

    private static boolean isOptionalExtra(String id) {
        return !MAP_IDS.contains(id) && !JMI.equals(id) && !REQUIRED_IDS.contains(id);
    }

    private static List<Pack.Backup> optionalRemovals(List<Path> jars, Set<String> ids,
                                                       Set<Pack.Backup> trustedBundles) throws IOException {
        if (ids.isEmpty()) return List.of();
        List<Pack.Backup> removals = new ArrayList<>();
        for (Path jar : jars) {
            if (!Files.isRegularFile(jar)) continue;
            boolean linked = Files.isSymbolicLink(jar);
            var config = descriptor(linked ? jar.toRealPath() : jar);
            if (!containsMod(config, ids)) continue;
            if (linked || metadata(config) == null || !Pack.safeBackupName(jar.getFileName().toString()))
                throw new IOException("Cannot safely back up " + jar.getFileName());
            Pack.Backup backup = snapshot(jar);
            if (!trustedBundles.contains(backup) && !embeddedDescriptors(jar).isEmpty())
                throw new IOException("Cannot safely back up " + jar.getFileName() + " with bundled mods");
            removals.add(backup);
        }
        return List.copyOf(removals);
    }

    private static boolean containsMod(UnmodifiableConfig config, Set<String> ids) {
        return !Collections.disjoint(modIds(config), ids);
    }

    private static Set<String> modIds(UnmodifiableConfig config) {
        if (config == null || !(config.get("mods") instanceof List<?> mods)) return Set.of();
        Set<String> ids = new HashSet<>();
        for (Object mod : mods) {
            if (mod instanceof UnmodifiableConfig entry && entry.get("modId") instanceof String id) ids.add(id);
        }
        return ids;
    }

    static List<Path> localJars(Path mods) throws IOException {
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

    static void validateRemovals(Path mods, List<Pack.Backup> removals, List<Pack.Backup> duplicates,
                                 List<Pack.Entry> keep, List<Pack.Entry> files, Path stage) throws IOException {
        if (removals.isEmpty()) return;
        Set<String> maps = new HashSet<>();
        Set<String> removedMapIds = new HashSet<>();
        Set<String> removedExtras = new HashSet<>();
        var bundles = new HashMap<String, String>();
        Set<String> leaving = new HashSet<>();
        for (var duplicate : duplicates) leaving.add(duplicate.name());
        for (var removal : removals) {
            var config = descriptor(mods.resolve(removal.name()));
            var metadata = metadata(config);
            if (metadata == null || !leaving.add(removal.name()))
                throw new IOException("Conflicting mod backup: " + removal.name());
            String map = removalMap(metadata, config);
            if (map != null) {
                maps.add(map);
                removedMapIds.add(metadata.id());
            } else if (isOptionalExtra(metadata.id())) {
                removedExtras.add(metadata.id());
                Path jar = mods.resolve(removal.name());
                for (var embedded : embeddedDescriptors(jar)) {
                    for (String id : modIds(embedded)) {
                        if (!isOptionalExtra(id)) throw new IOException("Cannot safely back up " + removal.name());
                        bundles.putIfAbsent(id, metadata.id());
                    }
                }
            } else {
                throw new IOException("Conflicting mod backup: " + removal.name());
            }
        }
        var local = localJars(mods);
        var current = new HashSet<>(mapRemovals(local, maps));
        // This local plan was generated from catalog-approved JARs or verified standalone copies.
        current.addAll(optionalRemovals(local, removedExtras, Set.copyOf(removals)));
        if (!current.equals(new HashSet<>(removals)))
            throw new IOException("Selected mod files changed before installation");
        removedMapIds.addAll(maps);
        // Check the final profile, including downloads replacing an old mod with different dependencies.
        Set<Path> remaining = new LinkedHashSet<>();
        for (var jar : local)
            if (!leaving.contains(jar.getFileName().toString())) remaining.add(jar);
        for (var file : files) remaining.add(stage.resolve(file.name()));
        for (var file : keep) remaining.add(mods.resolve(file.name()));

        var remainingDescriptors = new LinkedHashMap<Path, List<UnmodifiableConfig>>();
        for (Path jar : remaining) {
            Path path = Files.isSymbolicLink(jar) ? jar.toRealPath() : jar;
            var config = descriptor(path);
            checkRemainsInstalled(jar, config, removedMapIds, removedExtras);
            var descriptors = new ArrayList<UnmodifiableConfig>();
            if (config != null) descriptors.add(config);
            if (!removedExtras.isEmpty() && Files.isRegularFile(path)) descriptors.addAll(embeddedDescriptors(path));
            for (var desc : descriptors) {
                if (containsMod(desc, removedExtras))
                    throw new IOException("Mod backup conflicts with bundled mods in " + jar.getFileName());
                bundles.keySet().removeAll(modIds(desc));
            }
            remainingDescriptors.put(jar, descriptors);
        }
        var requiredExtras = new HashMap<String, String>(bundles);
        for (String id : removedExtras) requiredExtras.put(id, id);
        for (var entry : remainingDescriptors.entrySet())
            for (var config : entry.getValue())
                checkRequiredDependencies(entry.getKey(), config, removedMapIds, requiredExtras);
    }

    private static void checkMapDependencies(Path jar, Set<String> removedIds) throws IOException {
        var config = descriptor(jar.toRealPath());
        checkRemainsInstalled(jar, config, removedIds, Set.of());
        checkRequiredDependencies(jar, config, removedIds, Map.of());
    }

    private static void checkRemainsInstalled(Path jar, UnmodifiableConfig config, Set<String> removedMapIds,
                                              Set<String> removedExtras) throws IOException {
        var metadata = metadata(config);
        if ((metadata != null && removedMapIds.contains(metadata.id())) || containsMod(config, removedExtras))
            throw new IOException("Mod backup conflicts with the remaining profile: " + jar.getFileName());
    }

    private static void checkRequiredDependencies(Path jar, UnmodifiableConfig config,
                                                  Set<String> removedMapIds, Map<String, String> removedExtras) throws IOException {
        if (config == null) return;
        Object dependencies = config.get("dependencies");
        if (!(dependencies instanceof UnmodifiableConfig groups)) return;
        for (Object group : groups.valueMap().values()) {
            if (!(group instanceof List<?> entries)) continue;
            for (Object entry : entries) {
                String required = requiredClientMod(entry);
                if (required == null) continue;
                if (removedMapIds.contains(required)) throw new RequiredMapException(jar, required);
                String extra = removedExtras.get(required);
                if (extra != null) throw new RequiredOptionalModException(jar, extra);
            }
        }
    }

    static List<UnmodifiableConfig> embeddedDescriptors(Path jar) throws IOException {
        try (var zip = new ZipFile(jar.toFile())) {
            if (zip.getEntry(EMBEDDED_METADATA) == null) return List.of();
        } catch (java.util.zip.ZipException unrecognized) {
            return List.of();
        }
        var descriptors = new ArrayList<UnmodifiableConfig>();
        try (var zip = FileSystems.newFileSystem(jar)) {
            inspectEmbedded(zip, descriptors, new long[] {EMBEDDED_LIMIT}, 0);
        } catch (RuntimeException invalid) {
            throw new IOException("Cannot verify bundled mods in " + jar.getFileName(), invalid);
        }
        return descriptors;
    }

    private static void inspectEmbedded(FileSystem zip, List<UnmodifiableConfig> descriptors, long[] budget,
                                        int depth) throws IOException {
        if (!Files.exists(zip.getPath(EMBEDDED_METADATA))) return;
        if (depth == 8) throw new IOException("Too many levels of bundled jars");
        // Inspect every bundled JAR because the metadata can reference a path anywhere in the archive.
        try (var paths = Files.walk(zip.getPath("/"))) {
            var nestedJars = paths.filter(path -> Files.isRegularFile(path) &&
                    path.toString().toLowerCase(Locale.ROOT).endsWith(".jar")).limit(129).toList();
            if (nestedJars.size() > 128) throw new IOException("Too many bundled jars");
            for (Path entry : nestedJars) {
                if ((budget[0] -= Files.size(entry)) < 0) throw new IOException("Bundled jars exceed the inspection limit");
                try (var nested = FileSystems.newFileSystem(entry)) {
                    Path metadata = nested.getPath(METADATA);
                    if (Files.isRegularFile(metadata)) {
                        try (var in = Files.newInputStream(metadata)) {
                            descriptors.add(parseDescriptor(in));
                        }
                    }
                    inspectEmbedded(nested, descriptors, budget, depth + 1);
                }
            }
        }
    }

    static String requiredClientMod(Object entry) {
        if (!(entry instanceof UnmodifiableConfig dependency) || !requiredOnClient(dependency)) return null;
        Object id = dependency.get("modId");
        return id instanceof String required ? required : null;
    }

    static boolean requiredOnClient(UnmodifiableConfig dependency) {
        Object side = dependency.get("side");
        if (side instanceof String scope && "SERVER".equalsIgnoreCase(scope)) return false;
        Object type = dependency.get("type");
        // FML 4 defaults an absent type to REQUIRED and ignores the old mandatory field.
        return type == null || (type instanceof String kind && "required".equalsIgnoreCase(kind));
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
