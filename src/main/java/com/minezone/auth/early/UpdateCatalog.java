package com.minezone.auth.early;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Published files never point into the directory being changed by deployment. */
final class UpdateCatalog implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(UpdateCatalog.class.getName());
    private static final String DIRECTORY = "client-updates";
    private static final String POLICY = "optional-mods.json";
    private static final long REMOVAL_GRACE = TimeUnit.SECONDS.toNanos(30);
    private record Stamp(long size, FileTime modified, Object key) {}
    record Snapshot(Path root, List<String> names, byte[] index, byte[] optionalIndex,
                    OptionalOffer optional, List<Pack.Entry> manifest, Map<String, Path> objects) {
        Path directory() { return root.resolve(DIRECTORY); }
    }

    private final Path config;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("MineZone update catalog").factory());
    private final Consumer<Snapshot> changed;
    private final Set<Path> retired = new HashSet<>();
    private Map<String,Stamp> published;
    private Map<String,Stamp> candidate;
    private long stableSince;
    private boolean warned;
    private volatile Snapshot current;

    UpdateCatalog(Path config, List<String> names, Consumer<Snapshot> changed) throws Exception {
        this.config = config;
        this.changed = changed;
        if (names != null) {
            published = scan(config);
            current = build(names, published, false);
        } else if (!deploying()) {
            try {
                published = scan(config);
                current = build(select(published, false), published, false);
            } catch (IOException transientChange) {
                LOG.log(System.Logger.Level.WARNING, "Retrying initial update catalog in background", transientChange);
            }
        }
    }

    Snapshot current() { return current; }

    void start(Runnable expire, java.util.function.Supplier<Set<Path>> inUse) {
        worker.scheduleWithFixedDelay(() -> {
            try {
                expire.run();
                refresh();
                if (!retired.isEmpty()) {
                    var pinned = inUse.get();
                    retired.removeIf(root -> !pinned.contains(root) && clean(root));
                }
            } catch (Exception e) {
                if (!warned) LOG.log(System.Logger.Level.WARNING,
                        "MineZone: retaining previous update catalog, refresh failed", e);
                warned = true;
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    private static Map<String,Stamp> scan(Path config) throws IOException {
        var result = new TreeMap<String,Stamp>();
        try (var files = Files.list(config.resolve(DIRECTORY))) {
            for (var file : files.toList()) {
                String name = file.getFileName().toString();
                if (Pack.safe(name)) stamp(result, file);
            }
        }
        var policy = config.resolve(POLICY);
        if (!Files.notExists(policy, LinkOption.NOFOLLOW_LINKS)) stamp(result, policy);
        return result;
    }

    private static void stamp(Map<String,Stamp> result, Path path) throws IOException {
        var attr = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (attr.isRegularFile())
            result.put(path.getFileName().toString(), new Stamp(attr.size(), attr.lastModifiedTime(), attr.fileKey()));
    }

    private void refresh() throws Exception {
        if (deploying()) {
            candidate = null;
            return;
        }
        var observed = scan(config);
        if (current != null && observed.equals(published)) {
            candidate = null;
            warned = false;
            return;
        }
        if (!observed.equals(candidate)) {
            candidate = observed;
            stableSince = System.nanoTime();
            warned = false;
            return;
        }
        // A deployment may move the old JAR away before the replacement is visible.
        var selected = select(observed, true);
        if (current != null && selected.size() < current.names.size()
                && System.nanoTime() - stableSince < REMOVAL_GRACE) return;
        var next = build(selected, observed, true);
        if (current != null) retired.add(current.root);
        current = next;
        published = observed;
        candidate = null;
        warned = false;
        LOG.log(System.Logger.Level.INFO, "MineZone: refreshed client-updates: " + selected);
        changed.accept(next);
    }

    private boolean deploying() {
        // Both deployment workflows keep this directory until verification or rollback completes.
        return !Files.notExists(config.resolve("updates-info.json.deploy-lock"), LinkOption.NOFOLLOW_LINKS);
    }

    private List<String> select(Map<String,Stamp> observed, boolean strict) {
        var dir = config.resolve(DIRECTORY);
        return ServerManifest.select(observed.keySet().stream().filter(Pack::safe)
                .map(dir::resolve).toList(), (path, reason) -> {
                    String message = path.getFileName() + ": " + reason;
                    if (strict) throw new IllegalArgumentException(message);
                    LOG.log(System.Logger.Level.WARNING, "Skipping update JAR " + message);
                }).stream().map(p -> p.getFileName().toString()).toList();
    }

    private Snapshot build(List<String> names, Map<String,Stamp> expected, boolean live) throws Exception {
        var root = Files.createTempDirectory("minezone-catalog-");
        boolean keep = false;
        try {
            var dir = Files.createDirectory(root.resolve(DIRECTORY));
            if (expected.containsKey(POLICY)) copy(config.resolve(POLICY), root.resolve(POLICY));
            var entries = new ArrayList<Pack.Entry>();
            var objects = new HashMap<String,Path>();
            for (String name : names) {
                if (!Pack.safe(name)) throw new IOException("Unsupported JAR name: " + name);
                var stamp = expected.get(name);
                if (stamp == null || stamp.size <= 0 || stamp.size > 536870912L)
                    throw new IOException("Missing or invalid update JAR: " + name);
                Path file = dir.resolve(name);
                if (live && current != null && stamp.equals(published.get(name)) && current.names.contains(name)) {
                    // Link only private immutable copies, never a deployment file.
                    Path cached = current.directory().resolve(name);
                    try { Files.createLink(file, cached); }
                    catch (IOException | UnsupportedOperationException e) { copy(cached, file); }
                } else {
                    copy(config.resolve(DIRECTORY).resolve(name), file);
                }
                var hash = Pack.hash(file);
                entries.add(new Pack.Entry(name, Files.size(file), hash));
                objects.put(hash, file);
            }
            // A partial upload must never turn JMI into a standalone or mandatory download.
            // Filter before both indexes, including the startup fallback for invalid policies.
            if (entries.stream().noneMatch(e -> "journeymap".equals(ModInventory.id(dir.resolve(e.name()))))) {
                for (var it = entries.iterator(); it.hasNext();) {
                    var entry = it.next();
                    if (!"jmi".equals(ModInventory.id(dir.resolve(entry.name())))) continue;
                    LOG.log(System.Logger.Level.WARNING, "Skipping JMI without JourneyMap: " + entry.name());
                    it.remove();
                    objects.remove(entry.hash());
                    Files.delete(dir.resolve(entry.name())); // private snapshot copy only
                }
            }
            byte[] all = Pack.encode(entries);
            var optional = live ? OptionalMods.readCatalog(root, entries) : OptionalMods.load(root, entries);
            var required = optional.required(entries);
            var report = new ArrayList<>(required);
            optional.items().forEach(item -> report.add(item.file()));
            byte[] extra = optional.encode();
            var offer = optional.items().isEmpty() ? null : new OptionalOffer(extra);
            if (!expected.equals(scan(config)) || deploying()) throw new IOException("Update files changed during snapshot");
            var snapshot = new Snapshot(root, entries.stream().map(Pack.Entry::name).toList(), offer == null ? all : Pack.encode(required),
                    extra, offer, List.copyOf(report), Map.copyOf(objects));
            keep = true;
            return snapshot;
        } finally {
            if (!keep) clean(root);
        }
    }

    private static void copy(Path source, Path target) throws IOException {
        try (var in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS)) {
            Files.copy(in, target);
        }
    }

    private static boolean clean(Path root) {
        try (var paths = Files.walk(root)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            return true;
        } catch (IOException ex) {
            LOG.log(System.Logger.Level.WARNING, "Cannot remove update snapshot " + root, ex);
            return false;
        }
    }

    @Override public void close() {
        worker.execute(() -> {
            retired.forEach(UpdateCatalog::clean);
            if (current != null) clean(current.root);
        });
        worker.shutdown();
    }
}
