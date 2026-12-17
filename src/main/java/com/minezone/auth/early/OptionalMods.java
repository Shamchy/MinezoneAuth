package com.minezone.auth.early;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipFile;

/** Optional entries in one update catalog. All other manifest entries remain required. */
public record OptionalMods(List<Item> items) {
    public static final int MAX_BYTES = Pack.MAX_INDEX;
    private static final int MAX_ITEMS = 512;
    private static final int MAX_TITLE = 120;
    private static final int MAX_REQUIRES = 32;
    private static final int MAX_METADATA = 256 * 1024;
    private static final int MAX_CONFIG = 4 * 1024 * 1024;
    private static final int FORMAT = 1;
    private static final String DESCRIPTOR = "META-INF/neoforge.mods.toml";
    private static final System.Logger LOGGER = System.getLogger(OptionalMods.class.getName());
    // MineZone's client catalog. Explicit server rules and required dependency chains take priority.
    private static final Set<String> DEFAULT_OPTIONAL = Set.of(
            "appleskin", "atmospherics", "badoptimizations", "better_tab", "betteradvancedtooltips",
            "chat_heads", "chunky", "cloth_config", "clumps", "controlling", "craft_config", "createbetterfps",
            "enchdesc", "entityculling", "fallingtree", "ferritecore", "fzzy_config", "immediatelyfast", "iris",
            "jei", "jei_mekanism_multiblocks", "jeresources", "jmi", "journeymap", "lambdynlights", "lithium",
            "mezz_config_gui", "modernfix", "moreculling", "mousetweaks", "neoprotect", "notenoughanimations",
            "particlerain", "searchables", "sodium", "sodium_extra", "sound_physics_remastered", "spark",
            "subtle_effects", "tidypockets", "xaerominimap", "xaeroworldmap");

    public record Item(String id, String title, Pack.Entry file, List<String> requires) {
        public Item {
            if (!validId(id) || title == null || title.isBlank() || title.length() > MAX_TITLE
                    || title.chars().anyMatch(Character::isISOControl) || file == null)
                throw new IllegalArgumentException("Invalid optional mod");
            requires = List.copyOf(requires);
            if (requires.size() > MAX_REQUIRES || requires.stream().anyMatch(dep -> !validId(dep) || dep.equals(id))
                    || Set.copyOf(requires).size() != requires.size())
                throw new IllegalArgumentException("Invalid optional mod dependencies");
        }
    }

    public OptionalMods {
        items = List.copyOf(items);
        if (items.size() > MAX_ITEMS) throw new IllegalArgumentException("Too many optional mods");
        Set<String> ids = new HashSet<>();
        Set<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Item item : items) {
            if (!ids.add(item.id()) || !names.add(item.file().name()))
                throw new IllegalArgumentException("Duplicate optional mod");
        }
        for (Item item : items) {
            if (!ids.containsAll(item.requires()))
                throw new IllegalArgumentException("Unknown optional dependency");
        }
    }

    public List<Pack.Entry> required(List<Pack.Entry> all) {
        Set<Pack.Entry> optional = new HashSet<>();
        for (Item item : items) optional.add(item.file());
        return all.stream().filter(entry -> !optional.contains(entry)).toList();
    }

    public List<Pack.Entry> selected(Set<String> ids) {
        Set<String> enabled = resolve(ids);
        return items.stream().filter(item -> enabled.contains(item.id())).map(Item::file).toList();
    }

    public Set<String> resolve(Set<String> ids) {
        Map<String, List<String>> dependencies = new HashMap<>();
        for (Item item : items) dependencies.put(item.id(), item.requires());
        return closure(ids, dependencies);
    }

    private static Set<String> closure(Set<String> ids, Map<String, List<String>> dependencies) {
        var pending = new ArrayDeque<>(ids);
        Set<String> result = new HashSet<>();
        while (!pending.isEmpty()) {
            String id = pending.removeFirst();
            List<String> requires = dependencies.get(id);
            if (requires != null && result.add(id)) pending.addAll(requires);
        }
        return Set.copyOf(result);
    }

    public static OptionalMods load(Path config, List<Pack.Entry> all) {
        try {
            var optional = readCatalog(config, all);
            optional.encode();
            return optional;
        } catch (IOException | RuntimeException error) {
            LOGGER.log(System.Logger.Level.WARNING, "Optional mod catalog is invalid. All entries remain required.", error);
            return new OptionalMods(List.of());
        }
    }

    static OptionalMods readCatalog(Path config, List<Pack.Entry> all) throws IOException {
        var info = readInfo(config.resolve("optional-mods.json"));
        var clientUpdates = config.resolve("client-updates");
        var jars = new LinkedHashMap<String, CatalogJar>();
        Map<String, Set<String>> providers = new HashMap<>();
        var topLevelIds = new HashSet<String>();
        for (Pack.Entry file : all) {
            String name = file.name();
            Path path = clientUpdates.resolve(name);
            List<Descriptor> mods = descriptors(path);
            for (var mod : mods)
                if (!topLevelIds.add(mod.id())) throw new IOException("Multiple update files provide mod ID " + mod.id());
            List<Descriptor> embedded = new ArrayList<>();
            for (var descriptor : ModInventory.embeddedDescriptors(path)) embedded.addAll(descriptors(descriptor));

            List<Descriptor> supplied = new ArrayList<>(mods);
            supplied.addAll(embedded);
            Set<String> provided = new HashSet<>();
            Set<String> requires = new TreeSet<>();
            for (var mod : supplied) {
                provided.add(mod.id());
                providers.computeIfAbsent(mod.id(), key -> new HashSet<>()).add(name);
                requires.addAll(mod.requires());
                requires.addAll(configuredRequires(entryInfo(info, mod.id())));
            }
            requires.removeAll(provided);
            Descriptor choice = mods.size() == 1 ? mods.getFirst() : null;
            if (choice != null && (!optional(entryInfo(info, choice.id()), choice.id())
                    || supplied.stream().anyMatch(mod -> ModInventory.REQUIRED_IDS.contains(mod.id()))
                    || embedded.stream().anyMatch(mod -> {
                        var policy = entryInfo(info, mod.id());
                        return policy.has("optional") && !optional(policy, mod.id());
                    }))) choice = null;
            jars.put(name, new CatalogJar(file, choice, requires));
        }

        Set<String> roots = new HashSet<>();
        jars.forEach((name, jar) -> {
            if (jar.choice() == null) roots.add(name);
        });
        Map<String, List<String>> dependencies = new HashMap<>();
        for (var entry : jars.entrySet()) {
            Set<String> requires = new TreeSet<>();
            for (String id : entry.getValue().requires()) {
                Set<String> sources = providers.getOrDefault(id, Set.of());
                // An already required archive supplies the ID in every choice.
                if (sources.stream().noneMatch(roots::contains)) requires.addAll(sources);
            }
            dependencies.put(entry.getKey(), List.copyOf(requires));
        }
        Set<String> required = closure(roots, dependencies);
        List<Item> items = new ArrayList<>();
        for (var entry : jars.entrySet()) {
            String name = entry.getKey();
            if (required.contains(name)) continue;
            CatalogJar jar = entry.getValue();
            var choice = jar.choice();
            var requires = dependencies.get(name).stream().filter(dep -> !required.contains(dep))
                    .map(dep -> jars.get(dep).choice().id()).sorted().toList();
            items.add(new Item(choice.id(), title(entryInfo(info, choice.id()), choice.id(), choice.title()),
                    jar.file(), requires));
        }
        return new OptionalMods(items);
    }

    private record CatalogJar(Pack.Entry file, Descriptor choice, Set<String> requires) {}

    private static JsonObject readInfo(Path path) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return new JsonObject();
        try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = in.readNBytes(MAX_CONFIG + 1);
            if (data.length > MAX_CONFIG) throw new IOException("optional-mods.json is too large");
            return JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }

    private static JsonObject entryInfo(JsonObject info, String name) {
        var entry = info.get(name);
        return entry == null ? new JsonObject() : entry.getAsJsonObject();
    }

    private static boolean optional(JsonObject policy, String id) {
        var value = policy.get("optional");
        if (value == null) return DEFAULT_OPTIONAL.contains(id);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean())
            throw new IllegalArgumentException("Expected a boolean optional flag");
        return value.getAsBoolean();
    }

    private static String title(JsonObject policy, String id, String fallback) {
        var title = policy.get("title");
        if (title == null) return fallback;
        if (!title.isJsonPrimitive() || !title.getAsJsonPrimitive().isString())
            throw new IllegalArgumentException("Expected an optional mod title");
        String text = title.getAsString().strip();
        return text.isEmpty() || text.equals(id) ? fallback : text;
    }

    private static List<String> configuredRequires(JsonObject policy) {
        var value = policy.get("requires");
        if (value == null) return List.of();
        var requires = value.getAsJsonArray();
        if (requires.size() > MAX_REQUIRES) throw new IllegalArgumentException("Too many mod dependencies");
        var result = new ArrayList<String>();
        for (var entry : requires) {
            if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString() || !validId(entry.getAsString()))
                throw new IllegalArgumentException("Invalid configured mod dependency");
            result.add(entry.getAsString());
        }
        return List.copyOf(result);
    }

    private record Descriptor(String id, String title, List<String> requires) {}

    private static List<Descriptor> descriptors(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Update JAR is unavailable: " + path.getFileName());
        try (var jar = new ZipFile(path.toFile())) {
            var entry = jar.getEntry(DESCRIPTOR);
            if (entry == null) return List.of();
            if (jar.stream().filter(e -> DESCRIPTOR.equals(e.getName())).limit(2).count() != 1)
                throw new IOException("Duplicate NeoForge metadata: " + path.getFileName());
            try (var in = jar.getInputStream(entry)) {
                byte[] data = in.readNBytes(MAX_METADATA + 1);
                if (data.length > MAX_METADATA) throw new IOException("NeoForge metadata is too large");
                return descriptors(new TomlParser().parse(new String(data, StandardCharsets.UTF_8)));
            }
        }
    }

    private static List<Descriptor> descriptors(UnmodifiableConfig config) throws IOException {
        Object value = config.get("mods");
        if (!(value instanceof List<?> mods) || mods.isEmpty()) throw new IOException("Invalid NeoForge metadata");
        var descriptors = new ArrayList<Descriptor>();
        for (Object element : mods) {
            if (!(element instanceof UnmodifiableConfig mod)) throw new IOException("Invalid NeoForge mod");
            String id = mod.get("modId");
            if (!validId(id)) throw new IOException("Invalid NeoForge mod ID");
            Object displayName = mod.get("displayName");
            String title = displayName instanceof String text ? text.strip() : id;
            if (title.isBlank() || title.length() > MAX_TITLE || title.chars().anyMatch(Character::isISOControl))
                title = id;
            descriptors.add(new Descriptor(id, title, mandatory(config, id)));
        }
        return List.copyOf(descriptors);
    }

    private static List<String> mandatory(UnmodifiableConfig config, String id) throws IOException {
        Object value = config.get(List.of("dependencies", id));
        if (value == null) return List.of();
        if (!(value instanceof List<?> entries)) throw new IOException("Invalid NeoForge dependencies");
        var result = new TreeSet<String>();
        for (Object element : entries) {
            if (!(element instanceof UnmodifiableConfig dep)) throw new IOException("Invalid NeoForge dependency");
            if (ModInventory.requiredOnClient(dep)) {
                String dependency = dep.get("modId");
                if (!validId(dependency)) throw new IOException("Invalid NeoForge dependency ID");
                result.add(dependency);
            }
        }
        return List.copyOf(result);
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[a-z][a-z0-9_]{1,63}");
    }

    public byte[] encode() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeByte(FORMAT);
            out.writeInt(items.size());
            for (Item item : items) {
                out.writeUTF(item.id());
                out.writeUTF(item.title());
                out.writeUTF(item.file().name());
                out.writeLong(item.file().size());
                out.writeUTF(item.file().hash());
                out.writeByte(item.requires().size());
                for (String id : item.requires()) out.writeUTF(id);
                if (bytes.size() > MAX_BYTES) throw new IOException("Optional mod catalog is too large");
            }
        }
        return bytes.toByteArray();
    }

    public static OptionalMods decode(byte[] data) throws IOException {
        if (data.length > MAX_BYTES) throw new IOException("Optional mod catalog is too large");
        try (var in = new DataInputStream(new ByteArrayInputStream(data))) {
            if (in.readUnsignedByte() != FORMAT) throw new IOException("Unknown optional mod catalog version");
            int count = in.readInt();
            if (count < 0 || count > MAX_ITEMS) throw new IOException("Too many optional mods");
            var items = new ArrayList<Item>(count);
            for (int i = 0; i < count; i++) {
                String id = in.readUTF();
                String title = in.readUTF();
                var file = new Pack.Entry(in.readUTF(), in.readLong(), in.readUTF());
                int requires = in.readUnsignedByte();
                if (requires > MAX_REQUIRES) throw new IOException("Too many mod dependencies");
                var ids = new ArrayList<String>(requires);
                for (int j = 0; j < requires; j++) ids.add(in.readUTF());
                items.add(new Item(id, title, file, ids));
            }
            if (in.read() != -1) throw new IOException("Trailing optional mod sequence data");
            return new OptionalMods(items);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid optional mod catalog", ex);
        }
    }
}
