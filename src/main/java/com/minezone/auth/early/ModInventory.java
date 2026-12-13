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

    private ModInventory() {}

    record Metadata(String id, String version) {}

    static String id(Path path) {
        Metadata metadata = metadata(path);
        return metadata == null ? null : metadata.id();
    }

    static Metadata metadata(Path path) {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
        try (ZipFile jar = new ZipFile(path.toFile())) {
            var descriptor = jar.getEntry(METADATA);
            if (descriptor == null || descriptor.getSize() > LIMIT ||
                    jar.stream().filter(e -> METADATA.equals(e.getName())).limit(2).count() != 1) return null;
            try (var in = jar.getInputStream(descriptor)) {
                byte[] data = in.readNBytes(LIMIT + 1);
                if (data.length > LIMIT) return null;
                Object mods = new TomlParser().parse(new String(data, StandardCharsets.UTF_8)).get("mods");
                if (!(mods instanceof List<?> list) || list.size() != 1 ||
                        !(list.getFirst() instanceof UnmodifiableConfig mod)) return null;
                Object value = mod.get("modId");
                if (!(value instanceof String id) || !id.matches("[a-z][a-z0-9_]{1,63}")) return null;
                Object version = mod.get("version");
                return new Metadata(id, version instanceof String s ? s : null);
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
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
