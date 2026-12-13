package com.minezone.auth.client;

import com.minezone.auth.MinezoneAuth;
import com.minezone.auth.early.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import java.nio.file.Path;
import java.util.List;

public final class PreflightScreen extends Screen {
    private Path pinFile;
    private String address;
    private boolean confirm;
    private final Screen parent;
    private final Path mods = FMLPaths.MODSDIR.get().toAbsolutePath();
    private UpdatePeer peer;
    private List<Pack.Entry> files = List.of();
    private List<Pack.Entry> manifest = List.of();
    private List<Pack.Entry> duplicates = List.of();
    private String status = "Проверяем обновления…";
    private volatile long received;
    private long total;
    private int page;
    private boolean busy, ready;
    private Process helper;
    private List<String> launch = List.of();
    private long restartAt;

    private PreflightScreen(Screen parent) {
        super(Component.literal("MineZone  /  Обновление сборки"));
        this.parent = parent;
    }

    public static void receive(Minecraft mc, Screen parent, net.minecraft.network.Connection connection,
                               String server, LoginOffer offer, int transaction) {
        if (!connection.isConnected()) return;
        Screen joining = mc.screen;
        var screen = new PreflightScreen(parent);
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
                MinezoneAuth.LOGGER.info("MineZone sync: {} managed, {} downloads, {} duplicates",
                        manifest.size(),files.size(),duplicates.size());
                duplicates.forEach(e -> MinezoneAuth.LOGGER.info("MineZone duplicate: {}",e.name()));
                mc.execute(() -> {
                    if (!connection.isConnected() || mc.screen != joining) return;
                    if (files.isEmpty() && duplicates.isEmpty()) {
                        connection.send(new net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket(transaction,null));
                        return;
                    }
                    screen.files = files;
                    screen.manifest = manifest;
                    screen.duplicates = duplicates;
                    screen.total = files.stream().mapToLong(Pack.Entry::size).sum();
                    screen.status = "Скачать: "+files.size()+" ("+(screen.total+1023)/1024+" КБ)   •   Дубликаты: "+duplicates.size();
                    connection.disconnect(Component.literal("MineZone update"));
                    mc.setScreen(screen);
                });
            } catch (Exception ex) {
                mc.execute(() -> {
                    if (!connection.isConnected() || mc.screen != joining) return;
                    connection.disconnect(Component.literal("MineZone verification failed"));
                    mc.setScreen(screen);
                    screen.fail(ex);
                });
            }
        });
    }

    private void fail(Exception ex) {
        MinezoneAuth.LOGGER.error("Minezone update failed",ex);
        if (minecraft.screen != this) return;
        busy = false;
        confirm = false;
        status = "Ошибка обновления. Подробности в latest.log";
        if (ex instanceof java.security.cert.CertificateException)
            status = "Сертификат изменился. Свяжитесь с администратором.";
        rebuildWidgets();
    }

    private void download() {
        busy = true;
        received = 0;
        rebuildWidgets();
        Thread.startVirtualThread(() -> {
            try {
                var actual = peer.manifest();
                if (!Pack.decode(actual).equals(manifest) || !UpdatePeer.missing(mods,actual).equals(files)
                        || !ModInventory.backups(mods,manifest,files,null).equals(duplicates))
                    throw new java.io.IOException("Update manifest or local files changed");
                Path stage = Installer.stage(mods,peer,manifest,files,n -> received += n);
                java.nio.file.Files.createDirectories(pinFile.getParent());
                if (java.nio.file.Files.notExists(pinFile))
                    java.nio.file.Files.writeString(pinFile,peer.pin(),java.nio.file.StandardOpenOption.CREATE_NEW);
                if (!java.nio.file.Files.readString(pinFile).trim().equals(peer.pin()))
                    throw new java.security.cert.CertificateException("Certificate changed");
                minecraft.execute(() -> {
                    if (minecraft.screen != this) return;
                    try {
                        helper = Installer.prepare(stage);
                        launch = LaunchCommand.current();
                        restartAt = System.nanoTime()+7_000_000_000L;
                        busy = false;
                        ready = true;
                        status = "Закрой игру для установки и запусти из лаунчера";
                        rebuildWidgets();
                    } catch (Exception ex) { fail(ex); }
                });
            } catch (Exception ex) { minecraft.execute(() -> fail(ex)); }
        });
    }

    @Override public boolean shouldCloseOnEsc() { return !busy && !ready; }
    @Override public void tick() {
        if (!ready || launch.isEmpty() || helper == null) return;
        long remaining = restartAt - System.nanoTime();
        status = "Перезапуск после установки через "+Math.max(0,(remaining+999_999_999L)/1_000_000_000L)+" с";
        if (remaining <= 0) finish(true);
    }

    private void finish(boolean restart) {
        if (helper == null) return;
        if (!helper.isAlive()) {
            status = "Установщик остановился. Проверь install.log";
            ready = false;
            files = List.of();
            duplicates = List.of();
            rebuildWidgets();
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
    @Override public void onClose() { if (shouldCloseOnEsc()) minecraft.setScreen(parent); }

    @Override protected void init() {
        int x = width/2, y = height/2+40;
        if (busy) return;
        if (confirm) {
            addRenderableWidget(Button.builder(Component.translatable("minezoneauth.trust"),b -> {
                confirm=false;
                rebuildWidgets();
            }).bounds(x-98,y,196,20).build());
        } else if ((!files.isEmpty() || !duplicates.isEmpty()) && !ready) {
            String action = files.isEmpty() ? "Убрать в резервную копию" : "Обновить и сохранить копии";
            addRenderableWidget(Button.builder(Component.literal(action),b -> download()).bounds(x-98,y,196,20).build());
            if (page > 0) addRenderableWidget(Button.builder(Component.literal("<"),b -> {page--;rebuildWidgets();}).bounds(x-124,y,20,20).build());
            if ((page+1)*5 < files.size()+duplicates.size()) addRenderableWidget(Button.builder(Component.literal(">"),b -> {page++;rebuildWidgets();}).bounds(x+104,y,20,20).build());
        }
        if (ready && !launch.isEmpty()) {
            addRenderableWidget(Button.builder(Component.literal("Перезапустить сейчас"),b -> finish(true))
                    .bounds(x-98,y,196,20).build());
        }
        addRenderableWidget(Button.builder(Component.literal(ready?"Выйти без перезапуска":"Назад"),b -> {
            if (ready) finish(false); else onClose();
        }).bounds(x-98,y+24,196,20).build());
    }

    @Override public void render(GuiGraphics g,int mx,int my,float delta) {
        super.render(g,mx,my,delta);
        int x=width/2,y=height/2;
        g.drawCenteredString(font,title,x,y-83,0xFFCE74);
        String progress = total==0 ? "Проверка файлов…" : "Загрузка  "+received*100/total+"%";
        g.drawCenteredString(font,busy?progress:status,x,y-61,0xFFFFFF);
        if (confirm) {
            g.drawCenteredString(font,font.plainSubstrByWidth(address,width-24),x,y-41,0xFFFFFF);
            g.drawCenteredString(font,Component.translatable("minezoneauth.verify"),x,y-22,0xFFCE74);
            g.drawCenteredString(font,peer.pin().substring(0,32),x,y,0xBBD8F8);
            g.drawCenteredString(font,peer.pin().substring(32),x,y+13,0xBBD8F8);
            return;
        }
        for (int i=0;i<5 && page*5+i<files.size()+duplicates.size();i++) {
            int n=page*5+i;
            boolean backup=n>=files.size();
            String line=backup ? "В резерв: "+duplicates.get(n-files.size()).name() : "Скачать: "+files.get(n).name();
            g.drawCenteredString(font,font.plainSubstrByWidth(line,width-24),x,y-38+i*14,backup?0xFFCE74:0xBBD8F8);
        }
    }
}
