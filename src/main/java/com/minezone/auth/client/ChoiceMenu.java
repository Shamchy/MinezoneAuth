package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.early.ModChoices;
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
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/** Main-thread state keyed by the exact login that supplied the catalog. */
record ChoiceMenu(Path file, ModChoices choices) {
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

    private void open(Minecraft mc, Connection connection, Screen parent, ServerData server, ModChoices display) {
        boolean playing = server == null;
        var mods = ModList.get();
        boolean dual = MapChoicePreferences.bothAvailable(choices.catalog(), mods::isLoaded);
        mc.setScreen(MapChoiceViews.create(display, playing, dual, ids -> {
            var selection = choices.mapBundle(ids);
            var step = nextStep(choices, ids, mods::isLoaded, id -> missing(mods, id));
            if (step == Step.SAVE) {
                save(mc, connection, parent, server, selection, false, !playing);
                return;
            }
            mc.setScreen(MapChoiceViews.restartPrompt(step == Step.DOWNLOAD, action -> {
                switch (action) {
                    case NOW -> save(mc, connection, parent, server, selection, false, true);
                    case LATER -> save(mc, connection, parent, server, selection, true, false);
                    case CANCEL -> open(mc, connection, parent, server,
                            new ModChoices(choices.catalog(), selection, false));
                }
            }));
        }, () -> mc.setScreen(parent)));
    }

    enum Step { SAVE, RESTART, DOWNLOAD }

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

    private void save(Minecraft mc, Connection connection, Screen parent, ServerData server,
                      Set<String> selection, boolean defer, boolean reconnect) {
        boolean playing = server == null;
        var next = new ChoiceMenu(file, new ModChoices(choices.catalog(), selection, false));
        var saving = MapChoiceViews.prompt(MapChoiceViews.savingPrompt(), ignored -> {});
        mc.setScreen(saving);
        Thread.startVirtualThread(() -> {
            try {
                preferences.save(file, choices, next.choices, defer);
                mc.execute(() -> {
                    if (playing && !reconnect && !defer) next.remember(connection);
                    if (mc.screen != saving) return;
                    if (!reconnect) {
                        mc.setScreen(parent);
                        return;
                    }
                    // The regular login prepares the update before it can offer to restart.
                    var target = playing ? mc.getCurrentServer() : server;
                    if (target == null || playing && (mc.getConnection() == null
                            || mc.getConnection().getConnection() != connection)) {
                        mc.setScreen(parent);
                        return;
                    }
                    Screen returnTo = playing ? new JoinMultiplayerScreen(new TitleScreen()) : parent;
                    if (playing) connection.disconnect(Component.translatable("multiplayer.status.quitting"));
                    ConnectScreen.startConnecting(returnTo, mc, ServerAddress.parseString(target.ip), target, false, null);
                });
            } catch (Exception error) {
                MinezoneAuth.LOGGER.error("Failed to save client mod choices", error);
                mc.execute(() -> {
                    if (mc.screen == saving) mc.setScreen(MapChoiceViews.prompt(MapChoiceViews.saveFailedPrompt(),
                            retry -> {
                                if (retry) open(mc, connection, parent, server, next.choices);
                                else mc.setScreen(parent);
                            }));
                });
            }
        });
    }

    static final MapChoicePreferences preferences = new MapChoicePreferences();
}
