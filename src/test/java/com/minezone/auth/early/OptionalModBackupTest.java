package com.minezone.auth.early;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

public class OptionalModBackupTest {
    @Rule public TemporaryFolder root = new TemporaryFolder();

    @Test public void backsUpOnlyExplicitlyDisabledExtrasAndMapsInOneTransaction() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        Path disabled = jar(mods, "renamed-extra.jar", "", "visualextra");
        Path retained = jar(mods, "visualextra.jar", "", "privateaddon");
        Path map = jar(mods, "map.jar", "", "xaerominimap");
        Path config = Files.writeString(root.newFolder("config").toPath().resolve("visualextra.toml"), "settings");
        var removals = new ArrayList<>(ModInventory.optionalRemovals(mods, catalog("visualextra"), Set.of("visualextra")));
        assertEquals(List.of(backupOf(disabled)), removals);
        removals.addAll(ModInventory.mapRemovals(mods, Set.of("xaerominimap")));

        Path stage = Installer.stage(mods, null, List.of(entryOf(retained)), List.of(), n -> fail(), removals);
        assertTrue(Files.exists(disabled));
        assertTrue(Files.exists(map));
        Installer.apply(mods, stage);

        assertFalse(Files.exists(disabled));
        assertFalse(Files.exists(map));
        assertTrue(Files.exists(retained));
        assertEquals("settings", Files.readString(config));
        for (var removal : removals)
            assertEquals(removal, backupOf(stage.resolve("backup").resolve(removal.name())));
    }

    @Test public void rejectsMapAddonRequiredAndUnknownIdsEvenWithMatchingFiles() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        var catalog = catalog("journeymap", "jmi", "minezoneauth", "visualextra");
        for (String id : List.of("journeymap", "jmi", "minezoneauth", "privateaddon"))
            assertThrows(IllegalArgumentException.class,
                    () -> ModInventory.optionalRemovals(mods, catalog, Set.of(id)));
    }

    @Test public void refusesAnExtraPackagedWithAnotherMod() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        var mixed = jar(mods, "mixed.jar", "", "visualextra", "privateaddon");
        assertThrows(IOException.class,
                () -> ModInventory.optionalRemovals(mods, catalog("visualextra"), Set.of("visualextra")));
        assertTrue(Files.exists(mixed));
    }

    @Test public void backsUpExtrasWithBundledLibrariesAndRefusesBundledMods() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        var catalog = catalog("visualextra");
        var extras = Set.of("visualextra");
        var library = jarWithBundle(mods, "library.jar", "visualextra", null);
        assertEquals(List.of(backupOf(library)), ModInventory.optionalRemovals(mods, catalog, extras));

        var bundledMod = jarWithBundle(mods, "bundled-mod.jar", "visualextra", "[[mods]]\nmodId = \"other\"\n");
        assertThrows(IOException.class, () -> ModInventory.optionalRemovals(mods, catalog, extras));
        assertTrue(Files.exists(library));
        assertTrue(Files.exists(bundledMod));
    }

    @Test public void checksDependenciesOfRemainingBundledMods() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        Path disabled = jar(mods, "extra.jar", "", "visualextra");
        Path dependent = jarWithBundle(mods, "parent.jar", "parent", """
                [[mods]]
                modId = "dependent"
                [[dependencies.dependent]]
                modId = "visualextra"
                """);
        var removals = ModInventory.optionalRemovals(mods, catalog("visualextra"), Set.of("visualextra"));
        var conflict = assertThrows(ModInventory.RequiredOptionalModException.class,
                () -> Installer.stage(mods, null, List.of(), List.of(), n -> fail(), removals));
        assertEquals("visualextra", conflict.modId);
        assertTrue(Files.exists(disabled));
        assertTrue(Files.exists(dependent));
    }

    @Test public void keepsARequiredBundledModUnlessAnotherArchiveProvidesIt() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        String embedded = "[[mods]]\nmodId = \"bundled\"\n";
        Path disabled = jarWithBundle(mods, "extra.jar", "visualextra", embedded);
        var catalog = new OptionalMods(List.of(
                new OptionalMods.Item("visualextra", "Extra", entryOf(disabled), List.of())));
        jar(mods, "dependent.jar", """
                [[dependencies.dependent]]
                modId = "bundled"
                """, "dependent");
        var removals = ModInventory.optionalRemovals(mods, catalog, Set.of("visualextra"));
        assertEquals(List.of(backupOf(disabled)), removals);

        var conflict = assertThrows(ModInventory.RequiredOptionalModException.class,
                () -> Installer.stage(mods, null, List.of(), List.of(), n -> fail(), removals));
        assertEquals("visualextra", conflict.modId);

        Path provider = jarWithBundle(mods, "other.jar", "other", embedded);
        var stage = Installer.stage(mods, null, List.of(), List.of(), n -> fail(), removals);
        Installer.apply(mods, stage);
        assertTrue(Files.exists(provider));
        assertFalse(Files.exists(disabled));
    }

    @Test public void catalogUsesTheOuterArchiveToSatisfyAnEmbeddedModId() throws Exception {
        Path config = root.newFolder("catalog").toPath();
        Path updates = Files.createDirectory(config.resolve("client-updates"));
        var jei = entryOf(jarWithBundle(updates, "jei.jar", "jei", "[[mods]]\nmodId = \"mezz_config\"\n"));
        var gui = entryOf(jar(updates, "gui.jar", """
                [[dependencies.mezz_config_gui]]
                modId = "mezz_config"
                """, "mezz_config_gui"));
        var entries = List.of(jei, gui);

        var catalog = OptionalMods.readCatalog(config, entries);
        assertTrue(catalog.required(entries).isEmpty());
        assertEquals(Set.of("jei", "mezz_config_gui"), catalog.resolve(Set.of("mezz_config_gui")));
        assertEquals(Set.of("jei"), catalog.resolve(Set.of("jei")));
    }

    @Test public void catalogKeepsAnExtraRequiredByAnEmbeddedModOfARequiredArchive() throws Exception {
        Path config = root.newFolder("catalog").toPath();
        Path updates = Files.createDirectory(config.resolve("client-updates"));
        var required = entryOf(jarWithBundle(updates, "host.jar", "unknown_host", """
                [[mods]]
                modId = "bundled"
                [[dependencies.bundled]]
                modId = "appleskin"
                type = "required"
                side = "CLIENT"
                """));
        var appleSkin = entryOf(jar(updates, "apple.jar", "", "appleskin"));
        var mouseTweaks = entryOf(jar(updates, "mouse.jar", "", "mousetweaks"));
        var entries = List.of(required, appleSkin, mouseTweaks);

        var catalog = OptionalMods.readCatalog(config, entries);
        assertEquals(List.of(required, appleSkin), catalog.required(entries));
        assertEquals(Set.of("mousetweaks"), catalog.resolve(Set.of("mousetweaks")));
    }

    @Test public void refusesAnExtraStillRequiredByAnotherInstalledMod() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        Path disabled = jar(mods, "extra.jar", "", "visualextra");
        Path dependent = jar(mods, "dependent.jar", """
                [[dependencies.dependent]]
                modId = "visualextra"
                """, "dependent");
        var removals = ModInventory.optionalRemovals(mods, catalog("visualextra"), Set.of("visualextra"));
        var conflict = assertThrows(ModInventory.RequiredOptionalModException.class,
                () -> Installer.stage(mods, null, List.of(), List.of(), n -> fail(), removals));
        assertEquals("visualextra", conflict.modId);
        assertTrue(Files.exists(disabled));
        assertTrue(Files.exists(dependent));
    }

    @Test public void disablingOneConsumerKeepsTheSharedDependencyAndItsOwnDependency() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        Path disabled = jar(mods, "Controlling.jar", """
                [[dependencies.controlling]]
                modId = "searchables"
                type = "required"
                """, "controlling");
        Path shared = jar(mods, "Searchables.jar", """
                [[dependencies.searchables]]
                modId = "sharedcore"
                mandatory = false
                """, "searchables");
        Path core = jar(mods, "core.jar", "", "sharedcore");
        Path other = jarWithBundle(mods, "local-addon.jar", "localaddon", """
                [[mods]]
                modId = "bundle"
                [[dependencies.bundle]]
                modId = "searchables"
                type = "required"
                side = "CLIENT"
                """);
        var catalog = new OptionalMods(List.of(
                new OptionalMods.Item("controlling", "Controlling", entryOf(disabled), List.of("searchables")),
                new OptionalMods.Item("searchables", "Searchables", entryOf(shared), List.of("sharedcore")),
                new OptionalMods.Item("sharedcore", "Core", entryOf(core), List.of())));
        var previous = new ModChoices(catalog, Set.of(), false).combine(Set.of(), Set.of("controlling"));
        assertEquals(Set.of("controlling", "searchables", "sharedcore"), previous.extraIds());
        var choices = previous.combine(Set.of(), Set.of());
        var preference = mods.getParent().resolve("config").resolve("optional.properties");
        choices.save(preference, previous.extraIds());
        var saved = ModChoices.read(preference, catalog, previous.extraIds()::contains);
        assertEquals(Set.of(), saved.extraIds());
        var optedOut = saved.review(preference, previous.extraIds()::contains).disabled();
        assertEquals(previous.extraIds(), optedOut);

        var removals = ModInventory.optionalChoiceBackups(mods, catalog, optedOut, List.of());
        assertEquals(List.of(backupOf(disabled)), removals);
        var stage = Installer.stage(mods, null, List.of(), List.of(), n -> fail(), removals);
        Installer.apply(mods, stage);
        assertFalse(Files.exists(disabled));
        assertTrue(Files.exists(shared));
        assertTrue(Files.exists(core));
        assertTrue(Files.exists(other));
        assertEquals(List.of(), ModInventory.optionalChoiceBackups(mods, catalog, optedOut, List.of()));

        Files.delete(other);
        var orphaned = ModInventory.optionalChoiceBackups(mods, catalog, optedOut, List.of());
        assertEquals(Set.of(backupOf(shared), backupOf(core)), Set.copyOf(orphaned));
        Installer.apply(mods, Installer.stage(mods, null, List.of(), List.of(), n -> fail(), orphaned));
        assertFalse(Files.exists(shared));
        assertFalse(Files.exists(core));
    }

    @Test public void optionalAndServerOnlyDeclarationsDoNotRetainTheLibrary() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        Path library = jar(mods, "Searchables.jar", "", "searchables");
        jar(mods, "optional.jar", """
                [[dependencies.localaddon]]
                modId = "searchables"
                type = "optional"
                mandatory = true
                side = "CLIENT"
                [[dependencies.localaddon]]
                modId = "searchables"
                type = "required"
                side = "SERVER"
                """, "localaddon");
        var plan = ModInventory.optionalChoiceBackups(mods, catalog("searchables"),
                Set.of("searchables"), List.of());
        assertEquals(List.of(backupOf(library)), plan);
        Installer.apply(mods, Installer.stage(mods, null, List.of(), List.of(), n -> fail(), plan));
        assertFalse(Files.exists(library));
    }

    @Test public void refusesAnExtraRequiredByAStagedReplacementBeforeTouchingMods() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        Path disabled = jar(mods, "extra.jar", "", "visualextra");
        Path installed = jar(mods, "dependent.jar", "", "dependent");
        var removals = ModInventory.optionalRemovals(mods, catalog("visualextra"), Set.of("visualextra"));
        var stage = root.newFolder(".minezone-stage-test").toPath();
        Path replacement = jar(stage, "dependent.jar", """
                [[dependencies.dependent]]
                modId = "visualextra"
                type = "required"
                side = "CLIENT"
                """, "dependent");
        var moves = new ArrayList<>(removals);
        moves.add(backupOf(installed));
        Files.write(stage.resolve("index"), Pack.encode(List.of(entryOf(replacement))));
        Files.write(stage.resolve("keep"), Pack.encode(List.of()));
        Files.write(stage.resolve("remove"), Pack.encodeBackups(removals));
        Files.write(stage.resolve("move"), Pack.encodeBackups(moves));

        var conflict = assertThrows(ModInventory.RequiredOptionalModException.class,
                () -> Installer.apply(mods, stage));
        assertEquals("visualextra", conflict.modId);
        assertTrue(Files.exists(disabled));
        assertEquals(moves.getLast(), backupOf(installed));
        assertTrue(Files.exists(replacement));
        assertFalse(Files.exists(stage.resolve("backup")));
    }

    @Test public void refusesAnIncompatibleReplacementAndAllowsACompatibleOne() throws Exception {
        Path mods = root.newFolder("mods").toPath();
        Path old = versionedJar(mods, "Searchables-old.jar", "1.0.3", "", "searchables");
        Path consumer = jar(mods, "local-addon.jar", """
                [[dependencies.localaddon]]
                modId = "searchables"
                versionRange = "[1.0.3,)"
                mandatory = false
                """, "localaddon");
        var plannedBackup = List.of(backupOf(old));
        Path stage = root.newFolder(".minezone-stage-range").toPath();
        Path offered = versionedJar(stage, "Searchables.jar", "1.0.2", "", "searchables");
        var conflict = assertThrows(ReplacementDependencies.Conflict.class,
                () -> ReplacementDependencies.check(mods, stage, List.of(entryOf(offered)), plannedBackup));
        assertEquals("local-addon.jar", conflict.consumer);
        assertEquals("[1.0.3,)", conflict.range);
        assertEquals("1.0.2", conflict.replacement);
        assertEquals(plannedBackup.getFirst(), backupOf(old));
        assertTrue(Files.exists(consumer));
        assertFalse(Files.exists(stage.resolve("backup")));

        versionedJar(stage, "Searchables.jar", "1.0.4", "", "searchables");
        var entries = List.of(entryOf(offered));
        ReplacementDependencies.check(mods, stage, entries, plannedBackup);
        Files.write(stage.resolve("index"), Pack.encode(entries));
        Files.write(stage.resolve("keep"), Pack.encode(List.of()));
        Files.write(stage.resolve("move"), Pack.encodeBackups(plannedBackup));
        Installer.apply(mods, stage);
        assertFalse(Files.exists(old));
        assertTrue(Files.exists(mods.resolve("Searchables.jar")));
        assertTrue(Files.exists(consumer));
    }

    @Test public void catalogUsesCurrentLoaderDependencyTypeRules() throws Exception {
        Path config = root.newFolder("catalog").toPath();
        Path updates = Files.createDirectory(config.resolve("client-updates"));
        var appleSkin = entryOf(jar(updates, "apple.jar", "", "appleskin"));
        var mouseTweaks = entryOf(jar(updates, "mouse.jar", "", "mousetweaks"));
        var required = entryOf(jar(updates, "host.jar", """
                [[dependencies.localaddon]]
                modId = "appleskin"
                mandatory = false
                [[dependencies.localaddon]]
                modId = "mousetweaks"
                type = "optional"
                mandatory = true
                """, "localaddon"));
        var entries = List.of(appleSkin, mouseTweaks, required);
        var catalog = OptionalMods.readCatalog(config, entries);
        assertEquals(Set.of(appleSkin, required), Set.copyOf(catalog.required(entries)));
    }

    private static OptionalMods catalog(String... ids) {
        return new OptionalMods(java.util.Arrays.stream(ids)
                .map(id -> new OptionalMods.Item(id, id, new Pack.Entry(id + ".jar", 1, "a".repeat(64)), List.of()))
                .toList());
    }

    private static Pack.Entry entryOf(Path path) throws IOException {
        return new Pack.Entry(path.getFileName().toString(), Files.size(path), Pack.hash(path));
    }

    private static Pack.Backup backupOf(Path path) throws IOException {
        return new Pack.Backup(path.getFileName().toString(), Files.size(path), Pack.hash(path));
    }

    private static Path jar(Path mods, String name, String dependencies, String... ids) throws IOException {
        return versionedJar(mods, name, "1.0.0", dependencies, ids);
    }

    private static Path versionedJar(Path mods, String name, String version, String dependencies, String... ids) throws IOException {
        var descriptor = new StringBuilder();
        for (String id : ids)
            descriptor.append("[[mods]]\nmodId=\"").append(id).append("\"\nversion=\"").append(version).append("\"\n");
        descriptor.append(dependencies);
        Path path = mods.resolve(name);
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(descriptor.toString().getBytes(StandardCharsets.UTF_8));
        }
        return path;
    }

    private static Path jarWithBundle(Path mods, String filename, String id, String embeddedDescriptor) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            if (embeddedDescriptor != null) {
                zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
                zip.write(embeddedDescriptor.getBytes(StandardCharsets.UTF_8));
            } else {
                zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
                zip.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            }
        }
        Path path = mods.resolve(filename);
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            zip.putNextEntry(new ZipEntry("META-INF/neoforge.mods.toml"));
            zip.write(("[[mods]]\nmodId=\"" + id + "\"\n").getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("META-INF/jarjar/metadata.json"));
            zip.write("{\"jars\":[{\"path\":\"META-INF/jarjar/nested.jar\"}]}".getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("META-INF/jarjar/nested.jar"));
            bytes.writeTo(zip);
        }
        return path;
    }
}
