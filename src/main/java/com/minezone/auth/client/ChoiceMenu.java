package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.early.ModChoices;
import com.minezone.auth.early.OptionalMods;
import com.minezone.auth.early.Pack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.neoforged.fml.ModList;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/** Main-thread state keyed by the exact login that supplied the catalog. */
record ChoiceMenu(Path file, ModChoices choices, Set<String> newIds, List<Pack.Entry> required,
                  Set<String> currentFiles, Set<String> pendingBackupExtras) {
    ChoiceMenu(Path file, ModChoices choices, Set<String> newIds, List<Pack.Entry> required, Set<String> currentFiles) {
        this(file, choices, newIds, required, currentFiles, Set.of());
    }

    ChoiceMenu(Path file, ModChoices choices, Set<String> newIds) {
        this(file, choices, newIds, List.of(), Set.of());
    }
    ChoiceMenu(Path file, ModChoices choices) { this(file, choices, Set.of()); }

    ChoiceMenu withPendingExtraBackups(Set<String> pendingBackups) {
        return new ChoiceMenu(file, choices, newIds, required, currentFiles, pendingBackups);
    }

    // Key by the actual connection screen. Cancelling a login cannot affect a later attempt.
    private static final Map<Screen, ChoiceDraft> drafts = new WeakHashMap<>();

    static ChoiceDraft takeDraft(Screen joining) {
        return drafts.remove(joining);
    }

    private record Session(ChoiceMenu menu, MapPresentation presentation) {}
    private static final Map<Connection, Session> menus = new WeakHashMap<>();

    void remember(Connection connection) {
        menus.put(connection, new Session(this, MapPresentation.of(choices, ModList.get()::isLoaded)));
    }

    static MapPresentation presentation(Minecraft mc) {
        var listener = mc.getConnection();
        var session = listener == null ? null : menus.get(listener.getConnection());
        return session == null ? MapPresentation.UNMANAGED : session.presentation;
    }

    static boolean openInGame(Minecraft mc) {
        if (mc.getConnection() == null || mc.screen != null) return false;
        var connection = mc.getConnection().getConnection();
        var session = menus.get(connection);
        if (session == null) return false;
        session.menu.open(mc, connection, null, null);
        return true;
    }

    void open(Minecraft mc, Connection connection, Screen parent, ServerData server) {
        open(mc, connection, parent, server, preferences.display(file, choices));
    }

    static Component title(OptionalMods catalog) {
        return Component.translatable(ModChoices.hasExtras(catalog)
                ? "minezoneauth.optional_mods.title" : "minezoneauth.menu.maps");
    }

    void open(Minecraft mc, Connection connection, Screen parent, ServerData server, ModChoices draft) {
        if (draft.mapPrompt() || !ModChoices.hasExtras(draft.catalog())) {
            maps(mc, connection, parent, server, draft, () -> mc.setScreen(parent));
            return;
        }
        mc.setScreen(new OptionalModsScreen(draft, server == null,
                ids -> confirm(mc, connection, parent, server, draft.combine(draft.maps(), ids)),
                ModChoices.hasMaps(draft.catalog()) ? ids -> {
                    var edited = draft.combine(draft.maps(), ids);
                    maps(mc, connection, parent, server, edited, () -> open(mc, connection, parent, server, edited));
                } : null, () -> mc.setScreen(parent), server == null ? Set.of() : newIds,
                required, currentFiles, choices.extraIds(), pendingBackupExtras));
    }

    private void maps(Minecraft mc, Connection connection, Screen parent, ServerData server,
                      ModChoices draft, Runnable cancel) {
        boolean dual = MapChoicePreferences.bothAvailable(draft.catalog(), ModList.get()::isLoaded);
        mc.setScreen(MapChoiceViews.create(draft, server == null, dual, ids -> {
            var edited = draft.combine(ids, draft.extraIds());
            var blocker = mapConflict(choices, edited, ModList.get()::isLoaded);
            if (blocker != null) {
                var prompt = new MapChoiceViews.Prompt(title(draft.catalog()), Component.empty(),
                        Component.translatable("minezoneauth.extras.map_blocked", blocker),
                        Component.translatable("minezoneauth.extras.map_first"), Component.empty(),
                        List.of(Component.translatable("gui.back"), Component.translatable("gui.cancel")));
                mc.setScreen(MapChoiceViews.prompt(prompt, back -> {
                    if (back) {
                        // On first use, open the extras list with the installed map instead of looping.
                        if (draft.mapPrompt() && ModChoices.validMaps(draft.catalog(), draft.maps()))
                            open(mc, connection, parent, server, draft.combine(draft.maps(), draft.extraIds()));
                        else open(mc, connection, parent, server, draft);
                    } else mc.setScreen(parent);
                }));
                return;
            }
            if (ModChoices.hasExtras(draft.catalog())) open(mc, connection, parent, server, edited);
            else confirm(mc, connection, parent, server, edited);
        }, cancel));
    }

    private void confirm(Minecraft mc, Connection connection, Screen parent, ServerData server, ModChoices draft) {
        if (server != null) {
            reconnect(mc, parent, server, draft);
            return;
        }
        var mods = ModList.get();
        boolean extras = ModChoices.hasExtras(draft.catalog());
        boolean download = draft.catalog().items().stream().anyMatch(item -> draft.selected().contains(item.id())
                && (missing(mods, item.id()) || !ModChoices.MAP_IDS.contains(item.id())
                    && !"jmi".equals(item.id()) && !currentFiles.contains(item.file().name())));
        boolean removing = hasPendingExtraDisable(choices.extraIds(), draft, mods::isLoaded);
        if (!download && !removing && !needsRestart(choices, draft.maps(), mods::isLoaded)) {
            saveInGame(mc, connection, parent, draft, false);
            return;
        }
        mc.setScreen(MapChoiceViews.restartPrompt(download, extras, action -> {
            switch (action) {
                case NOW -> {
                    var target = mc.getCurrentServer();
                    if (target == null || mc.getConnection() == null || mc.getConnection().getConnection() != connection) {
                        mc.setScreen(parent);
                        return;
                    }
                    connection.disconnect(Component.translatable("multiplayer.status.quitting"));
                    reconnect(mc, new JoinMultiplayerScreen(new TitleScreen()), target, draft);
                }
                case LATER -> saveInGame(mc, connection, parent, draft, true);
                case CANCEL -> open(mc, connection, parent, server, draft);
            }
        }));
    }

    static boolean hasPendingExtraDisable(Set<String> savedExtras, ModChoices draft, Predicate<String> loaded) {
        return savedExtras.stream().anyMatch(id -> !draft.selected().contains(id)
                && draft.canToggleExtra(id) && loaded.test(id));
    }

    static Set<String> plannedExtraBackups(Set<String> disabled, List<Pack.Backup> removals,
                                         Function<String, String> loadedFileName) {
        if (disabled.isEmpty() || removals.isEmpty()) return Set.of();
        var names = removals.stream().map(Pack.Backup::name).collect(Collectors.toUnmodifiableSet());
        return disabled.stream().filter(id -> {
            String name = loadedFileName.apply(id);
            return name != null && names.contains(name);
        }).collect(Collectors.toUnmodifiableSet());
    }

    enum Step { SAVE, RESTART, DOWNLOAD }

    // A map edit is not consent to move a dependent add-on. Keep the old map until
    // the player has disabled the add-on and applied that change separately.
    static String mapConflict(ModChoices before, ModChoices after, Predicate<String> loaded) {
        if (before.maps().equals(after.maps()) || !after.maps().isEmpty()
                && MapChoicePreferences.fullCatalog(after.catalog())) return null;
        var removed = new java.util.HashSet<>(before.maps());
        removed.removeAll(after.maps());
        if (removed.isEmpty()) return null;
        boolean ambiguous = before.mapPrompt() && !ModChoices.validMaps(before.catalog(), before.maps());
        for (var item : before.extras()) {
            if (before.selected().contains(item.id()) && loaded.test(item.id())
                    && !java.util.Collections.disjoint(removed, before.catalog().resolve(Set.of(item.id())))
                    && (ambiguous || before.canToggleExtra(item.id())))
                return item.title();
        }
        return null;
    }

    // The updater confirms the exact file list (including JMI) before any backup.
    static Step nextStep(ModChoices choices, Set<String> maps, Predicate<String> loaded,
                         Predicate<String> missing) {
        if (maps.stream().anyMatch(missing)) return Step.DOWNLOAD;
        return needsRestart(choices, maps, loaded) ? Step.RESTART : Step.SAVE;
    }

    static boolean needsRestart(ModChoices choices, Set<String> maps, Predicate<String> loaded) {
        if (MapChoicePreferences.instant(choices, maps, loaded)) return false;
        return choices.catalog().resolve(ModChoices.MAP_IDS).stream().filter(ModChoices.MAP_IDS::contains)
                .anyMatch(id -> loaded.test(id) != maps.contains(id));
    }

    private static boolean missing(ModList mods, String id) {
        var mod = mods.getModFileById(id);
        return mod == null || Files.notExists(mod.getFile().getFilePath());
    }

    private void reconnect(Minecraft mc, Screen parent, ServerData target, ModChoices draft) {
        ConnectScreen.startConnecting(parent, mc, ServerAddress.parseString(target.ip), target, false, null);
        if (mc.screen instanceof ConnectScreen joining)
            drafts.put(joining, new ChoiceDraft(file, choices, draft, required));
    }

    private void saveInGame(Minecraft mc, Connection connection, Screen parent, ModChoices draft, boolean defer) {
        var next = new ChoiceMenu(file, draft, Set.of(), required, currentFiles);
        var saving = MapChoiceViews.prompt(MapChoiceViews.savingPrompt(ModChoices.hasExtras(choices.catalog())), ignored -> {});
        mc.setScreen(saving);
        Thread.startVirtualThread(() -> {
            try {
                preferences.save(file, choices, next.choices, defer, ModList.get()::isLoaded);
                mc.execute(() -> {
                    if (!defer) next.remember(connection);
                    if (mc.screen == saving) mc.setScreen(parent);
                });
            } catch (Exception error) {
                MinezoneAuth.LOGGER.error("Failed to save client mod choices", error);
                mc.execute(() -> {
                    if (mc.screen == saving) mc.setScreen(MapChoiceViews.prompt(MapChoiceViews.saveFailedPrompt(ModChoices.hasExtras(choices.catalog())),
                            retry -> {
                                if (retry) open(mc, connection, parent, null, next.choices);
                                else mc.setScreen(parent);
                            }));
                });
            }
        });
    }

    static final MapChoicePreferences preferences = new MapChoicePreferences();
}
