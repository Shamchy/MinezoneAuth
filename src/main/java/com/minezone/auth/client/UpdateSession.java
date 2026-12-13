package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.early.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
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
    private final Path mods = FMLPaths.MODSDIR.get().toAbsolutePath();
    private UpdatePeer peer;
    private List<Pack.Entry> files = List.of();
    private List<Pack.Entry> manifest = List.of();
    private List<Pack.Backup> duplicates = List.of();
    private String status = "Проверяем обновления…";
    private volatile long received;
    private long total;
    private boolean busy, ready;
    private Process helper;
    private List<String> launch = List.of();
    private long restartAt;

    private UpdateSession(Screen parent) {
        this.minecraft = Minecraft.getInstance();
        this.parent = parent;
    }

    public static void receive(Minecraft mc, Screen parent, net.minecraft.network.Connection connection,
                               String server, LoginOffer offer, int transaction) {
        if (!connection.isConnected()) return;
        Screen joining = mc.screen;
        var screen = new UpdateSession(parent);
        screen.reportsEnabled = offer.supportsReports();
        Thread.startVirtualThread(() -> {
            try {
                var ip = (java.net.InetSocketAddress)connection.getRemoteAddress();
                var address = ServerAddress.parseString(server);
                screen.address = address.getHost().toLowerCase(java.util.Locale.ROOT)+"@"+address.getPort();
                screen.peer = new UpdatePeer(ip.getAddress().getHostAddress(),offer.updatePort(ip.getPort()),offer.pin(),offer.ticket());
                String id = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(screen.address.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                screen.pinFile = FMLPaths.CONFIGDIR.get().resolve("minezoneauth/trusted").resolve(id+".sha256");
                if (java.nio.file.Files.exists(screen.pinFile)) {
                    if (!java.nio.file.Files.readString(screen.pinFile).trim().equals(offer.pin()))
                        throw new java.security.cert.CertificateException("Certificate changed for "+screen.address);
                } else screen.confirm = true;
                var files = UpdatePeer.missing(screen.mods,offer.index());
                var manifest = Pack.decode(offer.index());
                var duplicates = ModInventory.backups(screen.mods,manifest,files,null);
                MinezoneAuth.LOGGER.info("MineZone sync: {} managed, {} downloads, {} duplicates known before download",
                        manifest.size(),files.size(),duplicates.size());
                duplicates.forEach(e -> MinezoneAuth.LOGGER.info("MineZone duplicate: {}",e.name()));
                mc.execute(() -> {
                    if (!connection.isConnected() || mc.screen != joining) return;
                    SyncReport report = !screen.reportsEnabled ? null : !duplicates.isEmpty()
                            ? SyncReport.DUPLICATES : files.isEmpty() ? SyncReport.CLEAN : SyncReport.UPDATE;
                    if (files.isEmpty() && duplicates.isEmpty()) {
                        connection.send(new net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket(transaction,report));
                        return;
                    }
                    screen.files = files;
                    screen.manifest = manifest;
                    screen.duplicates = duplicates;
                    screen.total = files.stream().mapToLong(Pack.Entry::size).sum();
                    screen.status = files.isEmpty() ? "Дубликаты: "+duplicates.size()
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
        if (ex instanceof java.security.cert.CertificateException)
            status = "Сертификат изменился. Свяжитесь с администратором.";
        present();
    }

    private void download() {
        busy = true;
        received = 0;
        present();
        Thread.startVirtualThread(() -> {
            try {
                var actual = peer.manifest();
                if (!Pack.decode(actual).equals(manifest) || !UpdatePeer.missing(mods,actual).equals(files)
                        || !ModInventory.backups(mods,manifest,files,null).equals(duplicates))
                    throw new java.io.IOException("Update manifest or local files changed");
                if (reportsEnabled && !files.isEmpty()) {
                    var bits = new java.util.BitSet(manifest.size());
                    for (int i=0; i<manifest.size(); i++) if (files.contains(manifest.get(i))) bits.set(i);
                    try { peer.reportMissing(bits); }
                    catch (Exception ignored) { MinezoneAuth.LOGGER.debug("MineZone file report unavailable"); }
                }
                Path stage = Installer.stage(mods,peer,manifest,files,n -> received += n);
                var backups = Pack.decodeBackups(java.nio.file.Files.readAllBytes(stage.resolve("move")));
                MinezoneAuth.LOGGER.info("MineZone ready: {} downloads, {} files to back up", files.size(), backups.size());
                java.nio.file.Files.createDirectories(pinFile.getParent());
                if (java.nio.file.Files.notExists(pinFile))
                    java.nio.file.Files.writeString(pinFile,peer.pin(),java.nio.file.StandardOpenOption.CREATE_NEW);
                if (!java.nio.file.Files.readString(pinFile).trim().equals(peer.pin()))
                    throw new java.security.cert.CertificateException("Certificate changed");
                minecraft.execute(() -> {
                    if (view != null && minecraft.screen != view) return;
                    try {
                        helper = Installer.prepare(stage);
                        duplicates = backups;
                        launch = LaunchCommand.current();
                        restartAt = System.nanoTime()+7_000_000_000L;
                        busy = false;
                        ready = true;
                        status = "Закрой игру для установки и запусти из лаунчера";
                        present();
                    } catch (Exception ex) { fail(ex); }
                });
            } catch (Exception ex) { minecraft.execute(() -> fail(ex)); }
        });
    }

    private void tick() {
        if (!ready || launch.isEmpty() || helper == null) return;
        long remaining = restartAt - System.nanoTime();
        status = "Перезапуск после установки через "+Math.max(0,(remaining+999_999_999L)/1_000_000_000L)+" с";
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
        if (!busy) return Component.literal(status);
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
            if (confirm) {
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
                } else if (!files.isEmpty() || !duplicates.isEmpty()) {
                    if (!files.isEmpty()) lines.add(Component.literal("Старые версии могут вызвать ошибки при входе"));
                    action = Component.literal(files.isEmpty() ? "Убрать в резервную копию" : "Обновить и сохранить копии");
                    primary = this::download;
                }
                for (var file : files)
                    lines.add(Component.literal((ready ? "Установить: " : "Скачать: ")+file.name()));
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
