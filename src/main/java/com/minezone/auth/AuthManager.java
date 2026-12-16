package com.minezone.auth;

import com.minezone.auth.api.MineZoneAccess;
import com.minezone.auth.storage.StorageGuard;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.minezone.auth.storage.AccountStore;
import com.minezone.auth.storage.DatabaseBackups;
import com.minezone.auth.storage.RoleStore;
import com.minezone.auth.storage.AccountStore.Account;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class AuthManager {
    public static final long SESSION_MILLIS = 7L * 24L * 60L * 60L * 1000L;

    private static AuthManager INSTANCE;

    public static synchronized AuthManager get() {
        if (INSTANCE == null) {
            INSTANCE = new AuthManager();
        }
        return INSTANCE;
    }

    public static synchronized void shutdown() {
        INSTANCE = null;
    }

    private final AccountStore store;
    private final Path pacifyFile;
    private final Map<String, Account> accounts = new HashMap<>();
    private final RoleStore roles;
    private final Set<UUID> pending = new HashSet<>();
    private final Map<UUID, Connection> sessions = new HashMap<>();
    private final Map<UUID, Vec3> pendingPos = new HashMap<>();
    private final Map<String, String> pending2fa = new HashMap<>(); // ник -> секрет на этапе настройки QR
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private long lastHintTick = 0L;
    private boolean pacifyOn = false;

    private AuthManager() {
        Path dir = FMLPaths.CONFIGDIR.get().resolve("minezoneauth");
        pacifyFile = dir.resolve("pacify.json");
        try {
            StorageGuard.verifyBeforeOpen(dir);
            Files.createDirectories(dir);
            store = new AccountStore(dir);
            accounts.putAll(store.load());
            roles = new RoleStore(dir, accounts.keySet());
        } catch (IOException e) {
            throw new UncheckedIOException("MinezoneAuth cannot start with an unavailable account or permissions store", e);
        }
        load();
    }

    private void load() {
        pacifyOn = false;
        if (Files.exists(pacifyFile)) {
            try {
                String json = Files.readString(pacifyFile, StandardCharsets.UTF_8);
                com.google.gson.JsonObject obj = gson.fromJson(json, com.google.gson.JsonObject.class);
                if (obj != null && obj.has("on") && obj.get("on").isJsonPrimitive()) {
                    pacifyOn = obj.get("on").getAsBoolean();
                }
            } catch (Exception e) {
                MinezoneAuth.LOGGER.error("Cannot read pacify.json", e);
            }
        }
        MinezoneAuth.LOGGER.info("MinezoneAuth loaded: {} accounts, {} admins, owner configured={}, pacify={}",
                accounts.size(), admins().size(), !owner().isEmpty(), pacifyOn);
    }

    /** Server-thread snapshot. The command and integration API check player permissions. */
    public List<String> storageStatus() {
        var lines = new ArrayList<String>();
        lines.add("SQLite · аккаунтов " + accounts.size() + " · регионов " + Regions.get().all().size()
                + " · администраторов " + admins().size());
        for (var backup : DatabaseBackups.status()) {
            String result = backup.failed() ? "ошибка резервного копирования"
                    : backup.lastSuccess() == null ? "ожидается резервная копия" : "копия проверена";
            if (backup.lastSuccess() != null) result += " · " + backup.lastSuccess().truncatedTo(ChronoUnit.SECONDS);
            lines.add("SQLite · " + backup.database() + " · " + result);
        }
        return List.copyOf(lines);
    }

    private boolean save(String name, Account account) {
        try {
            store.save(name, account);
            accounts.put(name, account);
            return true;
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Cannot save the SQLite account row", e);
            return false;
        }
    }

    private void storageUnavailable(ServerPlayer player, String mode, String data) {
        send(player, new AuthPayloads.State(mode, "Хранилище аккаунтов временно недоступно. Попробуйте позже.", data));
    }

    public Set<String> admins() {
        return roles.admins();
    }

    public boolean isAdmin(String name) {
        return name != null && roles.admins().contains(name);
    }

    public Set<UUID> packArchitects() {
        return roles.architects();
    }

    public void importPackArchitects(Set<UUID> previous) throws IOException {
        roles.importPackArchitects(previous);
    }

    public void setPackArchitect(CommandSourceStack source, UUID player, boolean grant, int opLevel)
            throws IOException {
        if (source == null || !source.getServer().isSameThread() || !MineZoneAccess.canManagePacks(source, opLevel))
            throw new SecurityException("Pack management requires current server-side permission");
        roles.setArchitect(player, grant);
    }

    void setAdmin(MinecraftServer server, String name, boolean grant) throws IOException {
        if (grant == isAdmin(name)) return;
        if (grant && !accounts.containsKey(name)) throw new IllegalArgumentException("Account does not exist");
        roles.setAdmin(name, grant);
        pending2fa.remove(name);
        if (grant) {
            for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                if (!name.equals(player.getGameProfile().getName())) continue;
                sessions.remove(player.getUUID());
                player.connection.disconnect(Component.literal("Роль администратора назначена. Войдите заново с 2FA."));
            }
        }
    }

    public String owner() {
        return roles.owner();
    }

    public boolean isOwner(String name) {
        return !owner().isEmpty() && name != null && owner().equalsIgnoreCase(name);
    }

    /** «Мирный режим» мобов для владельца (переживает рестарт) */
    public boolean isPacifyOn() {
        return pacifyOn;
    }

    public void setPacifyOn(boolean v) {
        pacifyOn = v;
        try {
            Files.writeString(pacifyFile, "{\n  \"on\": " + v + "\n}\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Cannot save pacify.json", e);
        }
    }

    public boolean isPending(UUID uuid) {
        return pending.contains(uuid);
    }

    public boolean hasSession(ServerPlayer player) {
        return player.connection != null && !isPending(player.getUUID())
                && sessions.get(player.getUUID()) == player.connection.getConnection();
    }

    public void onJoin(ServerPlayer p) {
        sessions.remove(p.getUUID());
        String name = p.getGameProfile().getName();
        String ip = p.getIpAddress();
        Account acc = accounts.get(name);
        String adminEpoch = roles.adminEpoch(name);
        if (acc != null && (adminEpoch == null || acc.hasAdminVerification(adminEpoch))
                && sessionValid(acc, ip) && save(name, withSession(acc, ip, acc.secret2fa(), adminEpoch))) {
            sessions.put(p.getUUID(), p.connection.getConnection());
            p.sendSystemMessage(Component.literal("§aСессия активна — вход без пароля."));
            return;
        }

        pending.add(p.getUUID());
        pendingPos.put(p.getUUID(), p.position());
        p.setInvulnerable(true);
        if (acc == null) {
            send(p, new AuthPayloads.State("REGISTER",
                    "Добро пожаловать! Придумайте пароль для ника \"" + name + "\" (минимум 6 символов).", ""));
            return;
        }
        boolean need2fa = isAdmin(name) && acc.secret2fa() != null;
        send(p, new AuthPayloads.State(need2fa ? "LOGIN_2FA" : "LOGIN",
                need2fa ? "Введите пароль и код из приложения 2FA." : "Введите пароль.", ""));
    }

    private static Account withSession(Account account, String ip, String secret, String adminEpoch) {
        return new Account(account.salt(), account.hash(), secret, ip, System.currentTimeMillis(), adminEpoch);
    }

    private boolean sessionValid(Account acc, String ip) {
        return acc.lastIp() != null && acc.lastIp().equals(ip)
                && (System.currentTimeMillis() - acc.lastAuth()) < SESSION_MILLIS;
    }

    public void onLogout(ServerPlayer p) {
        pending2fa.remove(p.getGameProfile().getName());
        sessions.remove(p.getUUID(), p.connection.getConnection());
        pending.remove(p.getUUID());
        pendingPos.remove(p.getUUID());
    }

    public void tickAll(MinecraftServer server) {
        if (pending.isEmpty()) return;
        long now = System.currentTimeMillis();
        boolean hintDue = now - lastHintTick > 5000L;
        for (UUID id : new ArrayList<>(pending)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) {
                pending.remove(id);
                pendingPos.remove(id);
                continue;
            }
            Vec3 pos = pendingPos.get(id);
            if (pos == null) {
                pos = p.position();
                pendingPos.put(id, pos);
            }
            p.teleportTo(pos.x, pos.y, pos.z);
            p.setDeltaMovement(Vec3.ZERO);
            p.fallDistance = 0.0F;
            if (hintDue && !supportsAuthForm(p)) {
                p.sendSystemMessage(Component.literal("§e[Авторизация] §fОткройте панель входа. Без мода MinezoneAuth войти нельзя."));
            }
        }
        if (hintDue) lastHintTick = now;
    }

    public void handleSubmit(ServerPlayer p, AuthPayloads.Submit s) {
        String name = p.getGameProfile().getName();
        switch (s.mode()) {
            case "REGISTER" -> handleRegister(p, name, s);
            case "LOGIN" -> handleLogin(p, name, s);
            case "LOGIN_2FA" -> handleLogin2fa(p, name, s);
            case "VERIFY_2FA" -> handleVerify2fa(p, name, s);
            case "CLOSE" -> send(p, new AuthPayloads.State("OK", "", ""));
            default -> {
            }
        }
    }

    private void handleRegister(ServerPlayer p, String name, AuthPayloads.Submit s) {
        if (accounts.containsKey(name)) {
            send(p, new AuthPayloads.State("REGISTER", "Этот ник уже зарегистрирован. Перезайдите и войдите.", ""));
            return;
        }
        String pass = s.password() == null ? "" : s.password();
        if (pass.length() < 6) {
            send(p, new AuthPayloads.State("REGISTER", "Пароль слишком короткий — минимум 6 символов.", ""));
            return;
        }
        if (!pass.equals(s.confirm())) {
            send(p, new AuthPayloads.State("REGISTER", "Пароли не совпадают.", ""));
            return;
        }
        String salt = CryptoUtil.generateSalt();
        String hash = CryptoUtil.hash(pass, salt);
        boolean admin = isAdmin(name);
        String secret = admin ? CryptoUtil.generateTotpSecret() : null;
        Account acc = new Account(salt, hash, null, null, 0);
        if (!save(name, admin ? acc : withSession(acc, p.getIpAddress(), null, null))) {
            storageUnavailable(p, "REGISTER", "");
            return;
        }
        if (admin) {
            pending2fa.put(name, secret);
            send(p, new AuthPayloads.State("SHOW_2FA",
                    "Вы администратор — включена 2FA. Отсканируйте QR-код и введите код для подтверждения.", secret));
        } else {
            authOk(p);
            send(p, new AuthPayloads.State("OK", "Регистрация успешна! Добро пожаловать на Minezone.", ""));
        }
    }

    private void handleLogin(ServerPlayer p, String name, AuthPayloads.Submit s) {
        Account acc = accounts.get(name);
        if (acc == null) {
            send(p, new AuthPayloads.State("REGISTER", "Вы ещё не зарегистрированы. Придумайте пароль.", ""));
            return;
        }
        if (!CryptoUtil.verify(s.password() == null ? "" : s.password(), acc.salt(), acc.hash())) {
            send(p, new AuthPayloads.State("LOGIN", "Неверный пароль.", ""));
            return;
        }
        if (isAdmin(name)) {
            if (acc.secret2fa() != null) {
                send(p, new AuthPayloads.State("LOGIN_2FA", "Введите код 2FA из приложения.", ""));
                return;
            }
            // Админ без 2FA: выдаём QR для настройки (секрет сохраним после подтверждения кодом)
            String secret = pending2fa.computeIfAbsent(name, k -> CryptoUtil.generateTotpSecret());
            send(p, new AuthPayloads.State("SHOW_2FA",
                    "Вы администратор — включена 2FA. Отсканируйте QR-код и введите код для подтверждения.", secret));
            return;
        }
        if (!save(name, withSession(acc, p.getIpAddress(), acc.secret2fa(), null))) {
            storageUnavailable(p, "LOGIN", "");
            return;
        }
        authOk(p);
        send(p, new AuthPayloads.State("OK", "Успешный вход. Сессия активна 7 дней (на этом IP).", ""));
    }

    private void handleLogin2fa(ServerPlayer p, String name, AuthPayloads.Submit s) {
        Account acc = accounts.get(name);
        if (acc == null) {
            send(p, new AuthPayloads.State("REGISTER", "Вы ещё не зарегистрированы. Придумайте пароль.", ""));
            return;
        }
        if (!CryptoUtil.verify(s.password() == null ? "" : s.password(), acc.salt(), acc.hash())) {
            send(p, new AuthPayloads.State("LOGIN_2FA", "Неверный пароль.", ""));
            return;
        }
        if (acc.secret2fa() == null || !CryptoUtil.checkTotp(acc.secret2fa(), s.code())) {
            send(p, new AuthPayloads.State("LOGIN_2FA", "Неверный код 2FA.", ""));
            return;
        }
        if (!save(name, withSession(acc, p.getIpAddress(), acc.secret2fa(), roles.adminEpoch(name)))) {
            storageUnavailable(p, "LOGIN_2FA", "");
            return;
        }
        authOk(p);
        send(p, new AuthPayloads.State("OK", "Успешный вход. Сессия активна 7 дней (на этом IP).", ""));
    }

    private void handleVerify2fa(ServerPlayer p, String name, AuthPayloads.Submit s) {
        Account acc = accounts.get(name);
        if (acc == null) {
            send(p, new AuthPayloads.State("REGISTER", "Вы ещё не зарегистрированы. Придумайте пароль.", ""));
            return;
        }
        String secret = pending2fa.get(name);
        if (!isAdmin(name) || secret == null || acc.secret2fa() != null) {
            send(p, new AuthPayloads.State("LOGIN_2FA", "Нет активной настройки 2FA. Перезайдите.", ""));
            return;
        }
        if (!CryptoUtil.checkTotp(secret, s.code())) {
            send(p, new AuthPayloads.State("SHOW_2FA",
                    "§cНеверный код. Проверьте время на телефоне и попробуйте ещё раз.", secret));
            return;
        }
        if (!save(name, withSession(acc, p.getIpAddress(), secret, roles.adminEpoch(name)))) {
            storageUnavailable(p, "SHOW_2FA", secret);
            return;
        }
        pending2fa.remove(name);
        authOk(p);
        send(p, new AuthPayloads.State("OK", "2FA подтверждена! Вход защищён двухфакторной аутентификацией.", ""));
    }

    private void authOk(ServerPlayer p) {
        pending.remove(p.getUUID());
        pendingPos.remove(p.getUUID());
        sessions.put(p.getUUID(), p.connection.getConnection());
        p.setInvulnerable(false);
        p.sendSystemMessage(Component.literal("§aДобро пожаловать на Minezone!"));
    }

    String resetAccount(MinecraftServer server, String nick, boolean serverConsole) {
        if (isAdmin(nick)) return "Сначала отзовите роль администратора.";
        if (isOwner(nick)) return "Нельзя сбросить учётную запись владельца.";

        UUID connectedId = server.getPlayerList().getPlayers().stream()
                .filter(player -> nick.equals(player.getGameProfile().getName()))
                .map(ServerPlayer::getUUID)
                .findFirst().orElse(null);
        String restriction = architectResetRestriction(packArchitects(), connectedId, serverConsole);
        if (restriction != null) return restriction;

        try {
            store.delete(nick);
            accounts.remove(nick);
            pending2fa.remove(nick);
            return null;
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Cannot reset the SQLite account row", e);
            return "Не удалось сохранить сброс аккаунта.";
        }
    }

    static String architectResetRestriction(Set<UUID> architects, UUID connectedId, boolean serverConsole) {
        if (connectedId != null && architects.contains(connectedId)) return "Сначала отзовите роль архитектора.";
        if (connectedId == null && !architects.isEmpty() && !serverConsole) {
            return "Не удалось проверить роль архитектора. Сверьте UUID и выполните сброс в консоли.";
        }
        return null;
    }

    private boolean supportsAuthForm(ServerPlayer p) {
        return NetworkRegistry.hasChannel(p.connection, AuthPayloads.State.TYPE.id())
                && NetworkRegistry.hasChannel(p.connection, AuthPayloads.Submit.TYPE.id());
    }

    private void send(ServerPlayer p, AuthPayloads.State state) {
        PacketDistributor.sendToPlayer(p, state);
    }
}
