package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.early.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Owns the pre-login connection and installer. Never links to the UI Kit at class load. */
public final class UpdateSession {
    private final Minecraft minecraft;
    private Screen view;
    private Object activeView;
    private Path pinFile;
    private String address;
    private boolean confirm;
    private boolean reportsEnabled;
    private final Screen parent;
    private final ServerData server;
    private final Path mods = FMLPaths.MODSDIR.get().toAbsolutePath();
    private UpdatePeer peer;
    private byte[] optionalIndex;
    private Runnable editChoices;
    private ChoiceDraft draft;
    private StagedUpdate revised;
    private List<Pack.Entry> required = List.of();
    private java.util.Set<String> deselectedMaps = java.util.Set.of();
    private java.util.Set<String> disabledExtras = java.util.Set.of();
    private ModChoices choices = new ModChoices(new OptionalMods(List.of()), java.util.Set.of(), false);
    private List<Pack.Entry> files = List.of();
    private List<Pack.Entry> manifest = List.of();
    private List<Pack.Backup> removals = List.of();
    private List<Pack.Backup> duplicates = List.of();
    private String status = "Проверяем обновления…";
    private Component connectionFailure;
    private boolean certificateRejected;
    private String failedFile;
    private volatile long received;
    private long total;
    private boolean busy, ready, failed;
    private Process helper;
    private List<String> launch = List.of();
    private long restartAt;

    private UpdateSession(Screen parent, ServerData server) {
        this.minecraft = Minecraft.getInstance();
        this.parent = parent;
        this.server = server;
    }

    public static void receive(Minecraft mc, Screen parent, net.minecraft.network.Connection connection,
                               ServerData server, LoginOffer offer, OptionalOffer optional, int transaction) {
        if (!connection.isConnected()) return;
        Screen joining = mc.screen;
        var pending = ChoiceMenu.takeDraft(joining);
        var screen = new UpdateSession(parent, server);
        screen.reportsEnabled = offer.supportsReports();
        Thread.startVirtualThread(() -> {
            try {
                var ip = (java.net.InetSocketAddress)connection.getRemoteAddress();
                var address = ServerAddress.parseString(server.ip);
                screen.address = address.getHost().toLowerCase(java.util.Locale.ROOT)+"@"+address.getPort();
                screen.peer = new UpdatePeer(ip.getAddress().getHostAddress(),offer.updatePort(ip.getPort()),offer.pin(),offer.ticket());
                String id = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(screen.address.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                screen.pinFile = FMLPaths.CONFIGDIR.get().resolve("minezoneauth/trusted").resolve(id+".sha256");
                if (java.nio.file.Files.exists(screen.pinFile)) {
                    if (!java.nio.file.Files.readString(screen.pinFile).trim().equals(offer.pin()))
                        throw new java.security.cert.CertificateException("Certificate changed for "+screen.address);
                } else screen.confirm = true;
                screen.required = Pack.decode(offer.index());
                if (pending != null && optional == null) throw new UpdatePlanChangedException();
                ChoiceMenu menu = null;
                if (optional != null) {
                    screen.optionalIndex = optional.data();
                    var catalog = OptionalMods.decode(screen.optionalIndex);
                    // Isolate player decisions from other servers and changes of server identity.
                    Path file = FMLPaths.CONFIGDIR.get().resolve("minezoneauth/optional")
                            .resolve(id + "-" + offer.pin() + ".properties");
                    var mapPlan = ChoiceMenu.preferences.read(file, catalog, net.neoforged.fml.ModList.get()::isLoaded);
                    if (pending != null) {
                        if (!pending.matches(file, mapPlan.choices(), screen.required))
                            throw new UpdatePlanChangedException();
                        screen.draft = pending;
                        mapPlan = pending.preview(net.neoforged.fml.ModList.get()::isLoaded);
                    }
                    screen.choices = mapPlan.choices();
                    screen.deselectedMaps = mapPlan.removals();
                    screen.disabledExtras = mapPlan.disabled();
                    boolean changed = ExtraSelection.needsReview(screen.choices, screen.required);
                    menu = new ChoiceMenu(file, screen.choices, changed ? java.util.Set.of() : mapPlan.newIds());
                    if (screen.choices.prompt() || changed) {
                        var pendingBackups = previewPendingExtraBackups(screen.mods, catalog,
                                screen.deselectedMaps, screen.disabledExtras, UpdateSession::loadedModFileName);
                        var editor = screen.editor(menu, List.of(), List.of()).withPendingExtraBackups(pendingBackups);
                        MinezoneAuth.LOGGER.info("MineZone choices: maps={}, new extras={}, saved profile={}",
                                screen.choices.mapPrompt(), mapPlan.newIds().size(), java.nio.file.Files.isRegularFile(file));
                        mc.execute(() -> {
                            if (!connection.isConnected() || mc.screen != joining) return;
                            // The login timeout must not be a time limit for the player.
                            connection.disconnect(ChoiceMenu.title(catalog));
                            editor.open(mc, connection, parent, server);
                        });
                        return;
                    }
                }
                var manifest = screen.choices.managed(screen.required);
                var files = UpdatePeer.missing(screen.mods, Pack.encode(manifest));
                var preferences = menu == null || menu.choices().catalog().items().isEmpty() ? null
                        : screen.editor(menu, manifest, files);
                // A refused backup must leave the player a route back to their choices.
                if (preferences != null) {
                    screen.editChoices = () -> {
                        var original = screen.draft == null ? screen.choices : screen.draft.original();
                        var pendingBackups = ChoiceMenu.plannedExtraBackups(screen.disabledExtras, screen.removals,
                                UpdateSession::loadedModFileName);
                        var editor = new ChoiceMenu(preferences.file(), original, java.util.Set.of(),
                                screen.required, preferences.currentFiles(), pendingBackups);
                        editor.open(mc, connection, parent, server, screen.choices);
                    };
                }
                var removals = screen.plannedRemovals();
                var duplicates = BackupPlan.preview(screen.mods, manifest, files, screen.choices.catalog());
                boolean clean = files.isEmpty() && duplicates.isEmpty() && removals.isEmpty();
                if (clean && pending != null) {
                    // The final Next click is sufficient when no files need changing.
                    if (!mc.submit(() -> connection.isConnected() && mc.screen == joining).join()) return;
                    screen.commitDraft();
                }
                MinezoneAuth.LOGGER.info("MineZone sync: {} managed, {} downloads, {} duplicates known before download",
                        manifest.size(),files.size(),duplicates.size());
                duplicates.forEach(e -> MinezoneAuth.LOGGER.info("MineZone duplicate: {}",e.name()));
                mc.execute(() -> {
                    if (!connection.isConnected() || mc.screen != joining) return;
                    SyncReport report = !screen.reportsEnabled ? null : !duplicates.isEmpty()
                            ? SyncReport.DUPLICATES : files.isEmpty() ? SyncReport.CLEAN : SyncReport.UPDATE;
                    if (clean) {
                        if (preferences != null) preferences.remember(connection);
                        connection.send(new net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket(transaction,report));
                        return;
                    }
                    screen.files = files;
                    screen.manifest = manifest;
                    screen.duplicates = duplicates;
                    screen.removals = removals;
                    // Player-initiated map removal is neither a missing file nor a duplicate.
                    if (files.isEmpty() && duplicates.isEmpty()) report = null;
                    screen.total = files.stream().mapToLong(Pack.Entry::size).sum();
                    screen.status = screen.summary();
                    screen.showAfterReport(mc, joining, connection, transaction, report, null);
                });
            } catch (Exception ex) {
                mc.execute(() -> {
                    if (!connection.isConnected() || mc.screen != joining) return;
                    var report = screen.reportsEnabled ? SyncReport.FAILED : null;
                    screen.showAfterReport(mc, joining, connection, transaction, report, ex);
                });
            }
        });
    }

    // Runs on the login worker. Reuse verified hashes, including the full required set.
    private ChoiceMenu editor(ChoiceMenu menu, List<Pack.Entry> checked, List<Pack.Entry> missing)
            throws Exception {
        var verified = new java.util.HashSet<>(checked);
        var current = new java.util.HashSet<String>();
        var download = new java.util.HashSet<>(missing);
        for (var entry : checked) if (!download.contains(entry)) current.add(entry.name());
        if (checked.isEmpty()) {
            var needed = UpdatePeer.missing(mods, Pack.encode(required));
            for (var entry : required) if (!needed.contains(entry)) current.add(entry.name());
        }
        for (var item : choices.catalog().items()) {
            if (verified.contains(item.file())) continue;
            try {
                if (UpdatePeer.current(mods, item.file())) current.add(item.file().name());
            } catch (java.io.IOException unreadable) {
                // An unselected file must not prevent login. Selected files are checked again before staging.
                MinezoneAuth.LOGGER.debug("Could not verify optional file {}", item.file().name(), unreadable);
            }
        }
        return new ChoiceMenu(menu.file(), choices, menu.newIds(), required, java.util.Set.copyOf(current));
    }

    private void showAfterReport(Minecraft mc, Screen joining, net.minecraft.network.Connection connection,
                                 int transaction, SyncReport report, Exception error) {
        Runnable show = () -> {
            if (mc.screen != joining) return;
            connection.disconnect(Component.literal("MineZone update"));
            if (error != null) fail(error);
            else present();
        };
        if (report == null) show.run();
        else connection.send(new net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket(transaction,report),
                net.minecraft.network.PacketSendListener.thenRun(() -> mc.execute(show)));
    }

    private List<Pack.Backup> plannedRemovals() throws java.io.IOException {
        return plannedRemovals(mods, choices.catalog(), deselectedMaps, disabledExtras);
    }

    private static List<Pack.Backup> plannedRemovals(Path mods, OptionalMods catalog, Set<String> deselectedMaps,
                                                     Set<String> disabledExtras) throws java.io.IOException {
        var maps = ModInventory.mapRemovals(mods, deselectedMaps);
        var planned = new ArrayList<>(maps);
        planned.addAll(ModInventory.optionalChoiceBackups(mods, catalog, disabledExtras, maps));
        return List.copyOf(planned);
    }

    static Set<String> previewPendingExtraBackups(Path mods, OptionalMods catalog, Set<String> deselectedMaps,
                                                  Set<String> disabledExtras, Function<String, String> loadedFileName) {
        if (disabledExtras.isEmpty()) return Set.of();
        try {
            return ChoiceMenu.plannedExtraBackups(disabledExtras,
                    plannedRemovals(mods, catalog, deselectedMaps, disabledExtras), loadedFileName);
        } catch (java.io.IOException unreadable) {
            // The player can correct the selection even when the profile cannot be safely backed up.
            MinezoneAuth.LOGGER.debug("Could not preview optional mod backups", unreadable);
            return Set.of();
        }
    }

    private static String loadedModFileName(String modId) {
        var mod = ModList.get().getModFileById(modId);
        var name = mod == null ? null : mod.getFile().getFilePath().getFileName();
        return name == null ? null : name.toString();
    }

    private void commitDraft() throws java.io.IOException {
        if (draft == null) return;
        var installed = net.neoforged.fml.ModList.get();
        if (!draft.commit(ChoiceMenu.preferences, disabledExtras, deselectedMaps, installed::isLoaded))
            throw new UpdatePlanChangedException();
        draft = null;
    }

    private String summary() {
        var format = java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag(
                minecraft.getLanguageManager().getSelected().replace('_', '-')));
        format.setMaximumFractionDigits(1);
        return Component.translatable("minezoneauth.update.plan", files.size(),
                OptionalModsScreen.fileSize(total, format), removals.size() + duplicates.size()).getString();
    }

    private void reportFailure() {
        if (reportsEnabled && peer != null && (!files.isEmpty() || !duplicates.isEmpty())) {
            Thread.startVirtualThread(() -> {
                try { peer.reportFailure(); }
                catch (Exception ignored) { MinezoneAuth.LOGGER.debug("MineZone failure report unavailable"); }
            });
        }
    }

    private void fail(Exception ex) {
        reportFailure();
        failed = true;
        MinezoneAuth.LOGGER.error("Minezone update failed",ex);
        if (view != null && minecraft.screen != view) return;
        busy = false;
        confirm = false;
        revised = null;
        status = Component.translatable("minezoneauth.update.failed").getString();
        failedFile = null;
        connectionFailure = null;
        certificateRejected = false;
        if (ex instanceof ModInventory.RequiredOptionalModException conflict)
            status = Component.translatable("minezoneauth.selection.required", conflict.modId).getString();
        if (ex instanceof com.minezone.auth.early.ReplacementDependencies.Conflict conflict) {
            status = Component.translatable("minezoneauth.selection.version_conflict", conflict.library).getString();
            connectionFailure = Component.translatable("minezoneauth.selection.required_range",
                    conflict.consumer, conflict.library, conflict.range, conflict.replacement);
        }
        if (ex instanceof ModInventory.RequiredMapException conflict)
            status = Component.translatable("minezoneauth.update.required_map",
                    "jmi".equals(conflict.mapId) ? "JourneyMap + JMI" : conflict.mapId).getString();
        if (ex instanceof UpdatePeer.IncompleteResponseException incomplete) {
            connectionFailure = Component.translatable("minezoneauth.update.interrupted");
            failedFile = incomplete.fileName();
        }
        if (ex instanceof UpdatePlanChangedException)
            connectionFailure = Component.translatable("minezoneauth.update.plan_changed");
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.security.cert.CertificateException) {
                connectionFailure = Component.translatable("minezoneauth.update.certificate_error");
                certificateRejected = true;
                break;
            }
        }
        present();
    }

    private static final class UpdatePlanChangedException extends java.io.IOException {
        private UpdatePlanChangedException() { super("Update manifest or local files changed"); }
    }

    private void download() {
        if (busy || confirm || ready || minecraft.screen != view) return;
        busy = true;
        received = 0;
        present();
        Thread.startVirtualThread(() -> {
            try {
                var actual = peer.manifest();
                if (!Pack.decode(actual).equals(required)
                        || (optionalIndex != null && !java.util.Arrays.equals(optionalIndex, peer.optionalManifest()))
                        || !UpdatePeer.missing(mods, Pack.encode(manifest)).equals(files)
                        || !plannedRemovals().equals(removals)
                        || !BackupPlan.same(duplicates, BackupPlan.preview(mods, manifest, files, choices.catalog())))
                    throw new UpdatePlanChangedException();
                if (reportsEnabled && !files.isEmpty()) {
                    var bits = choices.missingMask(required, files);
                    try { peer.reportMissing(bits); }
                    catch (Exception ignored) { MinezoneAuth.LOGGER.debug("MineZone file report unavailable"); }
                }
                Path stage = Installer.stage(mods,peer,manifest,files,n -> received += n,removals);
                var staged = StagedUpdate.read(stage, files, manifest, removals);
                var expected = new ArrayList<>(duplicates);
                expected.addAll(removals);
                minecraft.execute(() -> {
                    if (minecraft.screen != view) {
                        Thread.startVirtualThread(staged::discard);
                        return;
                    }
                    if (staged.needsConsent(expected)) {
                        revised = staged;
                        busy = false;
                        status = Component.translatable("minezoneauth.update.revised", staged.backups().size()).getString();
                        present();
                    } else prepare(staged);
                });
            } catch (Exception ex) { minecraft.execute(() -> fail(ex)); }
        });
    }

    private void prepare(StagedUpdate staged) {
        if (minecraft.screen != view || confirm || ready) return;
        if (revised == null && !busy) return;
        if (revised != null) {
            if (revised != staged || busy) return;
            busy = true;
            present();
        }
        Thread.startVirtualThread(() -> {
            try {
                if (!staged.unchanged(mods, manifest, files, plannedRemovals())) throw new UpdatePlanChangedException();
                com.minezone.auth.early.ReplacementDependencies.check(mods, staged.path(), staged.files(), staged.backups());
                Files.createDirectories(pinFile.getParent());
                if (Files.notExists(pinFile))
                    Files.writeString(pinFile, peer.pin(), java.nio.file.StandardOpenOption.CREATE_NEW);
                if (!Files.readString(pinFile).trim().equals(peer.pin()))
                    throw new java.security.cert.CertificateException("Certificate changed");
                if (!minecraft.submit(() -> minecraft.screen == view).join()) {
                    staged.discard();
                    return;
                }
                commitDraft();
                Process prepared = Installer.prepare(staged.path());
                minecraft.execute(() -> showReady(prepared, staged.backups()));
            } catch (Exception ex) {
                staged.discard();
                minecraft.execute(() -> fail(ex));
            }
        });
    }

    private void showReady(Process prepared, List<Pack.Backup> backups) {
        if (view != null && minecraft.screen != view) {
            // Closing stdin alone would authorize installation on eventual game exit.
            prepared.destroyForcibly();
            return;
        }
        try {
            revised = null;
            helper = prepared;
            duplicates = backups;
            removals = List.of();
            launch = LaunchCommand.current();
            restartAt = System.nanoTime()+7_000_000_000L;
            busy = false;
            ready = true;
            status = Component.translatable("minezoneauth.update.close").getString();
            present();
        } catch (Exception ex) {
            prepared.destroyForcibly();
            helper = null;
            ready = false;
            fail(ex);
        }
    }

    private void tick() {
        if (!ready || launch.isEmpty() || helper == null) return;
        long remaining = restartAt - System.nanoTime();
        status = Component.translatable("minezoneauth.update.countdown", Math.max(0,(remaining+999_999_999L)/1_000_000_000L)).getString();
        if (remaining <= 0) finish(true);
    }

    private void finish(boolean restart) {
        if (helper == null) return;
        if (!helper.isAlive()) {
            reportFailure();
            status = Component.translatable("minezoneauth.update.installer_stopped").getString();
            ready = false;
            files = List.of();
            duplicates = List.of();
            present();
            return;
        }
        try {
            if (restart) Installer.requestRestart(helper,launch);
            else helper.getOutputStream().close();
        } catch (java.io.IOException error) {
            MinezoneAuth.LOGGER.warn("Restart unavailable. Launch Minecraft manually.");
        }
        helper = null;
        launch = List.of();
        minecraft.stop();
    }
    private Component statusLine() {
        if (!busy) return connectionFailure == null ? Component.literal(status) : connectionFailure;
        return total == 0 || received == total ? Component.translatable("minezoneauth.update.checking")
                : Component.translatable("minezoneauth.update.progress", received * 100 / total);
    }

    private void present() {
        var lines = new java.util.ArrayList<Component>();
        var icons = new java.util.HashMap<Integer, net.minecraft.resources.ResourceLocation>();
        var metadata = new java.util.HashMap<Integer, List<String>>();
        int firstFile = 0;
        Runnable primary = null;
        Runnable secondary = null;
        Component action = Component.empty();
        Component cancel = Component.translatable(ready ? "minezoneauth.update.exit" : "gui.back");
        if (!busy) {
            secondary = ready ? () -> finish(false) : () -> minecraft.setScreen(parent);
            if (!ready && !confirm && connectionFailure == null && editChoices != null
                    && (draft != null || failed || !removals.isEmpty()
                        || files.stream().anyMatch(file -> !required.contains(file)))) {
                cancel = ChoiceMenu.title(choices.catalog());
                secondary = editChoices;
            }
            if (connectionFailure != null) {
                if (!certificateRejected) {
                    action = Component.translatable("minezoneauth.update.reconnect");
                    primary = () -> ConnectScreen.startConnecting(parent, minecraft,
                            ServerAddress.parseString(server.ip), server, false, null);
                }
                if (failedFile != null)
                    lines.add(Component.translatable("minezoneauth.update.failed_file", failedFile));
            } else if (confirm) {
                lines.add(Component.literal(address));
                lines.add(Component.translatable("minezoneauth.verify"));
                lines.add(Component.literal(peer.pin().substring(0,32)));
                lines.add(Component.literal(peer.pin().substring(32)));
                action = Component.translatable("minezoneauth.trust");
                primary = () -> {
                    confirm = false;
                    present();
                };
            } else if (revised != null) {
                var pendingStage = revised;
                action = Component.translatable("minezoneauth.update.accept_revised");
                cancel = Component.translatable("gui.cancel");
                primary = () -> prepare(pendingStage);
                secondary = () -> {
                    if (busy || revised != pendingStage) return;
                    revised = null;
                    minecraft.setScreen(parent);
                    Thread.startVirtualThread(pendingStage::discard);
                };
                lines.add(Component.translatable("minezoneauth.update.check_backup"));
                firstFile = 1;
                for (var file : pendingStage.backups()) {
                    boolean known = duplicates.contains(file) || removals.contains(file);
                    addFile(lines, icons, "backup", (known ? "" : "+ ") + file.name());
                }
                for (var old : duplicates) {
                    if (pendingStage.backups().stream().noneMatch(file -> file.name().equals(old.name())))
                        addFile(lines, icons, "unchanged", old.name());
                }
                for (var file : files) addFile(lines, icons, "install", file.name());
            } else {
                if (ready) {
                    lines.add(Component.translatable("minezoneauth.update.summary", files.size(), duplicates.size()));
                    if (!launch.isEmpty()) {
                        action = Component.translatable("minezoneauth.update.restart");
                        primary = () -> finish(true);
                    }
                } else if (!files.isEmpty() || !duplicates.isEmpty() || !removals.isEmpty()) {
                    if (failed) lines.add(Component.literal(summary()));
                    else if (!duplicates.isEmpty() || !removals.isEmpty())
                        lines.add(Component.translatable("minezoneauth.update.after_exit"));
                    if (files.isEmpty()) action = Component.translatable("minezoneauth.update.backup_only");
                    else if (duplicates.isEmpty() && removals.isEmpty())
                        action = Component.translatable("minezoneauth.update.download");
                    else action = Component.translatable("minezoneauth.update.with_backup");
                    primary = this::download;
                }
                firstFile = lines.size();
                var locale = java.util.Locale.forLanguageTag(minecraft.getLanguageManager().getSelected().replace('_', '-'));
                var rows = UpdateRows.downloads(files, choices);
                for (var file : removals) rows.add(UpdateRows.backup(file));
                for (var file : duplicates) rows.add(UpdateRows.backup(file));
                for (var row : rows) {
                    metadata.put(lines.size(), row.metadata(locale));
                    addFile(lines, icons, row.group().equals("backup") ? "backup" : ready ? "install" : "fetch", row.file());
                }
            }
        }
        // An old screen must not submit a second action after navigation or a retry.
        var token = new Object();
        activeView = token;
        var model = new UpdateViews.Model(
                Component.translatable("minezoneauth.update.title"), this::statusLine,
                () -> busy && total > 0 ? (double)received / total : -1,
                List.copyOf(lines), List.of(action, cancel), guard(token, primary), guard(token, secondary),
                this::tick, busy || ready,
                java.util.Map.copyOf(icons), firstFile);
        UpdateViews.open(minecraft, model, screen -> view = screen, java.util.Map.copyOf(metadata));
    }

    private Runnable guard(Object token, Runnable action) {
        if (action == null) return null;
        return () -> {
            if (activeView == token && minecraft.screen == view) {
                activeView = null;
                action.run();
            }
        };
    }

    private static void addFile(List<Component> lines, java.util.Map<Integer, net.minecraft.resources.ResourceLocation> icons,
                                String action, String filename) {
        var icon = ModIcons.forFile(filename);
        if (icon != null) icons.put(lines.size(), icon);
        lines.add(Component.translatable("minezoneauth.update." + action, filename));
    }
}
