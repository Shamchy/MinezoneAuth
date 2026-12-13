package com.minezone.auth.early;

import org.apache.maven.artifact.versioning.ComparableVersion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Selects verified candidates before building the login manifest. */
public final class ServerManifest {
    private static final long MAX_JAR_SIZE = 512L * 1024 * 1024;
    private static final Pattern FILE_VERSION =
            Pattern.compile(".*-(\\d+(?:\\.\\d+)*(?:-prerelease\\.\\d+)?)\\.jar");
    private static final Pattern DEV_VERSION = Pattern.compile("-prerelease\\.(\\d+)$");

    private ServerManifest() {}

    public static List<Path> select(List<Path> files, BiConsumer<Path, String> skipped) {
        Map<String, Candidate> byId = new HashMap<>();
        List<Path> selected = new ArrayList<>();
        for (Path path : files.stream().sorted().toList()) {
            String name = path.getFileName().toString();
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                    || !name.toLowerCase(Locale.ROOT).endsWith(".jar")) continue;
            if (!Pack.safe(name)) {
                skipped.accept(path, "unsupported JAR name");
                continue;
            }
            try (var jar = new JarFile(path.toFile(), false)) {
                if (jar.size() == 0 || Files.size(path) > MAX_JAR_SIZE) {
                    skipped.accept(path, "empty or oversized JAR");
                    continue;
                }
                var metadata = ModInventory.metadata(path);
                if (metadata == null) {
                    // Preserve legacy distribution of libraries and JARs with multiple mod IDs.
                    selected.add(path);
                    continue;
                }
                var candidate = new Candidate(path, version(metadata.version(), jar));
                byId.merge(metadata.id(), candidate,
                        (a, b) -> b.version().compareTo(a.version()) > 0 ? b : a);
            } catch (IOException ex) {
                skipped.accept(path, "unreadable JAR: " + ex.getMessage());
            }
        }
        byId.values().forEach(candidate -> selected.add(candidate.path()));
        Map<String, List<Path>> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (var path : selected) {
            byName.computeIfAbsent(path.getFileName().toString(), name -> new ArrayList<>()).add(path);
        }
        return byName.values().stream().filter(matches -> {
            if (matches.size() == 1) return true;
            matches.forEach(path -> skipped.accept(path, "JAR name differs only by letter case"));
            return false;
        }).map(List::getFirst).toList();
    }

    /** Only the current full Auth JAR can be offered to the old Windows client. */
    public static boolean isCurrentAuth(Path path, String version) {
        if (!version.matches("[0-9]+\\.[0-9]+\\.[0-9]+(?:-prerelease\\.[0-9]+)?")) return false;
        String name = path.getFileName().toString();
        String base = "minezoneauth-" + version;
        if (!name.equals(base + ".jar") && !name.equals(base + "-all.jar")) return false;
        var metadata = ModInventory.metadata(path);
        if (metadata == null || !"minezoneauth".equals(metadata.id()) || !version.equals(metadata.version()))
            return false;
        try (var jar = new JarFile(path.toFile(), false)) {
            return jar.getEntry("com/minezone/auth/MinezoneAuth.class") != null
                    && jar.getEntry("com/minezone/auth/early/Installer.class") != null
                    && jar.getEntry("META-INF/jarjar/metadata.json") != null;
        } catch (IOException ignored) {
            return false;
        }
    }

    private static ComparableVersion version(String text, JarFile jar) throws IOException {
        if ("${file.jarVersion}".equals(text)) {
            var manifest = jar.getManifest();
            text = manifest == null ? null
                    : manifest.getMainAttributes().getValue(Attributes.Name.IMPLEMENTATION_VERSION);
        }
        if (text == null || text.isBlank() || text.contains("${")) {
            var fallback = FILE_VERSION.matcher(Path.of(jar.getName()).getFileName().toString());
            text = fallback.matches() ? fallback.group(1) : "0";
        }
        // Maven recognises rc as a qualifier that precedes a stable release.
        return new ComparableVersion(DEV_VERSION.matcher(text.trim()).replaceFirst("-rc.$1"));
    }

    private record Candidate(Path path, ComparableVersion version) {}
}
