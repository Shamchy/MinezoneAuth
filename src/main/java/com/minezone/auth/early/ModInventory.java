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

    static String id(Path path) {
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
                return value instanceof String s && s.matches("[a-z][a-z0-9_]{1,63}") ? s : null;
            }
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    /** Before download only exact local matches are authoritative. After download include staged JARs. */
    public static List<Pack.Entry> backups(Path mods, List<Pack.Entry> index,
                                           List<Pack.Entry> downloads, Path stage) throws IOException {
        Set<String> managed = new HashSet<>();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        List<Pack.Entry> move = new ArrayList<>();
        for (var entry : index) {
            names.add(entry.name());
            Path local = mods.resolve(entry.name());
            boolean replace = downloads.contains(entry);
            if (replace && stage == null) continue;
            Path canonical = replace ? stage.resolve(entry.name()) : local;
            String mod = id(canonical);
            if (mod != null && !managed.add(mod))
                throw new IOException("Multiple manifest entries for " + mod);
            if (replace && Files.exists(local, LinkOption.NOFOLLOW_LINKS)) {
                if (mod == null || !mod.equals(id(local)))
                    throw new IOException("Cannot safely replace " + entry.name());
                move.add(snapshot(local));
            }
        }
        if (!managed.isEmpty()) {
            try (var paths = Files.list(mods)) {
                for (Path local : paths.sorted().toList()) {
                    String name = local.getFileName().toString();
                    if (names.contains(name) || !Pack.safe(name)) continue;
                    String mod = id(local);
                    if (mod != null && managed.contains(mod)) move.add(snapshot(local));
                }
            }
        }
        return List.copyOf(move);
    }

    private static Pack.Entry snapshot(Path file) throws IOException {
        return new Pack.Entry(file.getFileName().toString(), Files.size(file), Pack.hash(file));
    }
}
