package com.minezone.auth.early;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.jar.JarFile;

/** Runs in NeoForge before starting the standalone installer. */
public final class ReplacementDependencies {
    private ReplacementDependencies() {}

    public static final class Conflict extends IOException {
        public final String consumer;
        public final String library;
        public final String range;
        public final String replacement;

        private Conflict(Path consumer, String library, String range, String replacement) {
            super(consumer.getFileName() + " requires " + library + " " + range + ", offered " + replacement);
            this.consumer = consumer.getFileName().toString();
            this.library = library;
            this.range = range;
            this.replacement = replacement;
        }
    }

    public static void check(Path mods, Path stage, List<Pack.Entry> downloads,
                             List<Pack.Backup> backups) throws IOException {
        if (downloads.isEmpty() || backups.isEmpty()) return;
        var leaving = new HashSet<String>();
        var installed = new HashMap<String, List<String>>();
        for (var backup : backups) {
            leaving.add(backup.name());
            Path old = mods.resolve(backup.name());
            var metadata = ModInventory.metadata(old);
            if (metadata != null)
                installed.computeIfAbsent(metadata.id(), ignored -> new ArrayList<>()).add(version(old, metadata));
        }
        var replacements = new HashMap<String, String>();
        for (var entry : downloads) {
            Path jar = stage.resolve(entry.name());
            var metadata = ModInventory.metadata(jar);
            if (metadata == null || !installed.containsKey(metadata.id())) continue;
            String replacement = version(jar, metadata);
            if (!installed.get(metadata.id()).stream().allMatch(replacement::equals))
                replacements.put(metadata.id(), replacement);
        }
        if (replacements.isEmpty()) return;

        for (var jar : ModInventory.localJars(mods)) {
            if (!leaving.contains(jar.getFileName().toString())) checkJar(jar, replacements);
        }
        for (var entry : downloads) checkJar(stage.resolve(entry.name()), replacements);
    }

    private static String version(Path path, ModInventory.Metadata metadata) throws IOException {
        if (metadata == null) throw new IOException("Mod file changed: " + path.getFileName());
        String version = metadata.version();
        if (version == null) return "1";
        if (!version.contains("${file.jarVersion}")) return version;
        try (var jar = new JarFile(path.toFile())) {
            var manifest = jar.getManifest();
            String value = manifest == null ? null : manifest.getMainAttributes().getValue("Implementation-Version");
            return version.replace("${file.jarVersion}", value == null ? "0.0NONE" : value);
        }
    }

    private static void checkJar(Path jar, Map<String, String> replacements) throws IOException {
        if (!Files.isRegularFile(jar)) return;
        Path source = Files.isSymbolicLink(jar) ? jar.toRealPath() : jar;
        checkDescriptor(jar, ModInventory.descriptor(source), replacements);
        for (var embedded : ModInventory.embeddedDescriptors(source)) checkDescriptor(jar, embedded, replacements);
    }

    private static void checkDescriptor(Path jar, UnmodifiableConfig descriptor,
                                        Map<String, String> replacements) throws IOException {
        if (descriptor == null || !(descriptor.get("dependencies") instanceof UnmodifiableConfig dependencies)) return;
        for (Object group : dependencies.valueMap().values()) {
            if (!(group instanceof List<?> entries)) continue;
            for (Object entry : entries) {
                var id = ModInventory.requiredClientMod(entry);
                if (id == null || !replacements.containsKey(id)) continue;
                var dependency = (UnmodifiableConfig) entry;
                if (!(dependency.get("versionRange") instanceof String spec) || spec.isEmpty()) continue;
                String version = replacements.get(id);
                try {
                    if (!"0.0NONE".equals(version) && !version.contains("${")
                            && VersionRange.createFromVersionSpec(spec).containsVersion(new DefaultArtifactVersion(version)))
                        continue;
                } catch (InvalidVersionSpecificationException invalid) {
                    throw new IOException("Invalid dependency range in " + jar.getFileName() + ": " + spec, invalid);
                }
                throw new Conflict(jar, id, spec, version);
            }
        }
    }
}
