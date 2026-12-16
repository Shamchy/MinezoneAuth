package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.early.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import java.nio.file.Path;
import java.util.List;

/** Owns the pre-login connection and installer. Never links to the UI Kit at class load. */
public final class UpdateSession {
    private final Minecraft minecraft;
    private Screen view;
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
    private List<Pack.Entry> required = List.of();
    private java.util.Set<String> deselectedMaps = java.util.Set.of();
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
    private boolean busy, ready;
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
                ChoiceMenu menu = null;
                if (optional != null) {
                    screen.optionalIndex = optional.data();
                    var catalog = OptionalMods.decode(screen.optionalIndex);
                    // Isolate player decisions from other servers and changes of server identity.
                    Path file = FMLPaths.CONFIGDIR.get().resolve("minezoneauth/optional")
                            .resolve(id + "-" + offer.pin() + ".properties");
                    var mapPlan = ChoiceMenu.preferences.read(file, catalog, net.neoforged.fml.ModList.get()::isLoaded);
                    screen.choices = mapPlan.choices();
                    screen.deselectedMaps = mapPlan.removals();
                    if (ModChoices.hasMaps(catalog)) {
                        menu = new ChoiceMenu(file, screen.choices);
                        var firstChoice = menu;
                        screen.editChoices = () -> firstChoice.open(mc, connection, parent, server);
                    }
                    if (screen.choices.prompt()) {
                        mc.execute(() -> {
                            if (!connection.isConnected() || mc.screen != joining) return;
                            // The login timeout must not be a time limit for the player.
                            connection.disconnect(Component.translatable("minezoneauth.menu.maps"));
                            screen.editChoices.run();
                        });
                        return;
                    }
                }
                var preferences = menu;
                var manifest = screen.choices.managed(screen.required);
                var files = UpdatePeer.missing(screen.mods, Pack.encode(manifest));
                var removals = ModInventory.mapRemovals(screen.mods, screen.deselectedMaps);
                var duplicates = ModInventory.backups(screen.mods,manifest,files,null);
                MinezoneAuth.LOGGER.info("MineZone sync: {} managed, {} downloads, {} duplicates known before download",
                        manifest.size(),files.size(),duplicates.size());
                duplicates.forEach(e -> MinezoneAuth.LOGGER.info("MineZone duplicate: {}",e.name()));
                mc.execute(() -> {
                    if (!connection.isConnected() || mc.screen != joining) return;
                    SyncReport report = !screen.reportsEnabled ? null : !duplicates.isEmpty()
                            ? SyncReport.DUPLICATES : files.isEmpty() ? SyncReport.CLEAN : SyncReport.UPDATE;
                    if (files.isEmpty() && duplicates.isEmpty() && removals.isEmpty()) {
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
                    screen.status = !removals.isEmpty()
                            ? "Установить: "+files.size()+" • Файлов в резерв: "+removals.size()
                            : files.isEmpty() ? "Дубликаты: "+duplicates.size()
                            : "Скачать: "+files.size()+" ("+(screen.total+1023)/1024+" КБ) • Проверим дубликаты";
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
        MinezoneAuth.LOGGER.error("Minezone update failed",ex);
        if (view != null && minecraft.screen != view) return;
        busy = false;
        confirm = false;
        status = "Ошибка обновления. Подробности в latest.log";
        failedFile = null;
        connectionFailure = null;
        certificateRejected = false;
        if (ex instanceof ModInventory.RequiredMapException conflict)
            status = "jmi".equals(conflict.mapId) ? "Другому моду нужен JMI. Оставьте JourneyMap."
                    : "Другому моду нужна карта " + conflict.mapId + ". Выберите её.";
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
        busy = true;
        received = 0;
        present();
        Thread.startVirtualThread(() -> {
            try {
                var actual = peer.manifest();
                if (!Pack.decode(actual).equals(required)
                        || (optionalIndex != null && !java.util.Arrays.equals(optionalIndex, peer.optionalManifest()))
                        || !UpdatePeer.missing(mods, Pack.encode(manifest)).equals(files)
                        || !ModInventory.mapRemovals(mods, deselectedMaps).equals(removals)
                        || !ModInventory.backups(mods,manifest,files,null).equals(duplicates))
                    throw new UpdatePlanChangedException();
                if (reportsEnabled && !files.isEmpty()) {
                    var bits = choices.missingMask(required, files);
                    try { peer.reportMissing(bits); }
                    catch (Exception ignored) { MinezoneAuth.LOGGER.debug("MineZone file report unavailable"); }
                }
                Path stage = Installer.stage(mods,peer,manifest,files,n -> received += n,removals);
                var backups = Pack.decodeBackups(java.nio.file.Files.readAllBytes(stage.resolve("move")));
                MinezoneAuth.LOGGER.info("MineZone ready: {} downloads, {} files to back up", files.size(), backups.size());
                java.nio.file.Files.createDirectories(pinFile.getParent());
                if (java.nio.file.Files.notExists(pinFile))
                    java.nio.file.Files.writeString(pinFile,peer.pin(),java.nio.file.StandardOpenOption.CREATE_NEW);
                if (!java.nio.file.Files.readString(pinFile).trim().equals(peer.pin()))
                    throw new java.security.cert.CertificateException("Certificate changed");
                minecraft.execute(() -> {
                    if (view != null && minecraft.screen != view) return;
                    Thread.startVirtualThread(() -> {
                        try {
                            Process prepared = Installer.prepare(stage);
                            minecraft.execute(() -> showReady(prepared, backups));
                        } catch (Exception ex) { minecraft.execute(() -> fail(ex)); }
                    });
                });
            } catch (Exception ex) { minecraft.execute(() -> fail(ex)); }
        });
    }

    private void showReady(Process prepared, List<Pack.Backup> backups) {
        if (view != null && minecraft.screen != view) {
            // Closing stdin alone would authorize installation on eventual game exit.
            prepared.destroyForcibly();
            return;
        }
        try {
            helper = prepared;
            duplicates = backups;
            removals = List.of();
            launch = LaunchCommand.current();
            restartAt = System.nanoTime()+7_000_000_000L;
            busy = false;
            ready = true;
            status = "Закройте игру для установки обновлений";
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
        status = "Игра закроется через "+Math.max(0,(remaining+999_999_999L)/1_000_000_000L)+" с для установки";
        if (remaining <= 0) finish(true);
    }

    private void finish(boolean restart) {
        if (helper == null) return;
        if (!helper.isAlive()) {
            reportFailure();
            status = "Установщик остановился. Проверь install.log";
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
        return Component.literal(total == 0 ? "Проверка файлов…" : "Загрузка  " + received * 100 / total + "%");
    }

    private void present() {
        var lines = new java.util.ArrayList<Component>();
        Runnable primary = null;
        Runnable secondary = null;
        Component action = Component.empty();
        Component cancel = Component.literal(ready ? "Выйти без перезапуска" : "Назад");
        if (!busy) {
            secondary = ready ? () -> finish(false) : () -> minecraft.setScreen(parent);
            if (!ready && !confirm && connectionFailure == null && editChoices != null) {
                cancel = Component.translatable("minezoneauth.menu.maps");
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
                primary = () -> { confirm = false; present(); };
            } else {
                if (ready) {
                    lines.add(Component.literal("К установке: "+files.size()+" • В резерв: "+duplicates.size()));
                    if (!launch.isEmpty()) {
                        action = Component.literal("Перезапустить сейчас");
                        primary = () -> finish(true);
                    }
                } else if (!files.isEmpty() || !duplicates.isEmpty() || !removals.isEmpty()) {
                    if (!files.isEmpty()) lines.add(Component.literal("Замена файлов начнётся после выхода из игры"));
                    action = Component.literal(files.isEmpty() ? "Убрать в резервную копию" : "Обновить и сохранить копии");
                    primary = this::download;
                }
                for (var file : files)
                    lines.add(Component.literal((ready ? "Установить: " : "Скачать: ")+file.name()));
                for (var file : removals) lines.add(Component.literal("В резерв: "+file.name()));
                for (var file : duplicates) lines.add(Component.literal("В резерв: "+file.name()));
            }
        }
        var model = new UpdateViews.Model(
                Component.literal("MineZone  /  Обновление сборки"), this::statusLine,
                () -> busy && total > 0 ? (double)received / total : -1,
                List.copyOf(lines), List.of(action, cancel), primary, secondary, this::tick, busy || ready);
        UpdateViews.open(minecraft, model, screen -> view = screen);
    }
}
