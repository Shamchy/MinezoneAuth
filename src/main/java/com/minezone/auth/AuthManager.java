package com.minezone.auth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class AuthManager {
    public static final long SESSION_MILLIS = 7L * 24L * 60L * 60L * 1000L;

    private static AuthManager INSTANCE;

    public static AuthManager get() {
        if (INSTANCE == null) {
            INSTANCE = new AuthManager();
        }
        return INSTANCE;
    }

    public static final class Account {
        public String salt;
        public String hash;
        public String secret2fa;
        public String lastIp;
        public long lastAuth;
    }

    private final Path dir;
    private final Path accountsFile;
    private final Path adminsFile;
    private final Path ownerFile;
    private final Path pacifyFile;
    private final Map<String, Account> accounts = new HashMap<>();
    private final Set<String> admins = new HashSet<>();
    private final Set<UUID> pending = new HashSet<>();
    private final Map<UUID, Vec3> pendingPos = new HashMap<>();
    private final Map<String, String> pending2fa = new HashMap<>(); // ник -> секрет на этапе настройки QR
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    private long lastHintTick = 0L;
    private String owner = "";
    private boolean pacifyOn = false;

    private AuthManager() {
        dir = FMLPaths.CONFIGDIR.get().resolve("minezoneauth");
        accountsFile = dir.resolve("accounts.json");
        adminsFile = dir.resolve("admins.txt");
        ownerFile = dir.resolve("owner.txt");
        pacifyFile = dir.resolve("pacify.json");
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Cannot create config dir", e);
        }
        load();
    }

    private void load() {
        admins.clear();
        accounts.clear();
        if (Files.exists(adminsFile)) {
            try {
                for (String line : Files.readAllLines(adminsFile, StandardCharsets.UTF_8)) {
                    String n = line.trim().replace("\uFEFF", "");
                    if (!n.isEmpty() && !n.startsWith("#")) {
                        admins.add(n);
                    }
                }
            } catch (IOException e) {
                MinezoneAuth.LOGGER.error("Cannot read admins.txt", e);
            }
        }
        if (Files.exists(accountsFile)) {
            try {
                String json = Files.readString(accountsFile, StandardCharsets.UTF_8);
                Type type = new TypeToken<Map<String, Account>>() {}.getType();
                Map<String, Account> loaded = gson.fromJson(json, type);
                if (loaded != null) {
                    accounts.putAll(loaded);
                }
            } catch (Exception e) {
                MinezoneAuth.LOGGER.error("Cannot read accounts.json", e);
            }
        }
        owner = "";
        if (Files.exists(ownerFile)) {
            try {
                for (String line : Files.readAllLines(ownerFile, StandardCharsets.UTF_8)) {
                    String n = line.trim().replace("\uFEFF", "");
                    if (!n.isEmpty() && !n.startsWith("#")) {
                        owner = n;
                        break;
                    }
                }
            } catch (IOException e) {
                MinezoneAuth.LOGGER.error("Cannot read owner.txt", e);
            }
        }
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
        MinezoneAuth.LOGGER.info("MinezoneAuth loaded: {} accounts, {} admins, owner={}, pacify={}",
                accounts.size(), admins.size(), owner.isEmpty() ? "(нет)" : owner, pacifyOn);
    }

    private void save() {
        try {
            Files.writeString(accountsFile, gson.toJson(accounts), StandardCharsets.UTF_8);
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Cannot save accounts.json", e);
        }
    }

    public Set<String> admins() {
        return admins;
    }

    public boolean isAdmin(String name) {
        return admins.contains(name);
    }

    /** Ник владельца сервера из config/minezoneauth/owner.txt */
    public String owner() {
        return owner;
    }

    public boolean isOwner(String name) {
        return !owner.isEmpty() && name != null && owner.equalsIgnoreCase(name);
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

    public void onJoin(ServerPlayer p) {
        String name = p.getGameProfile().getName();
        String ip = p.getIpAddress();
        Account acc = accounts.get(name);
        if (acc == null) {
            pending.add(p.getUUID());
            pendingPos.put(p.getUUID(), p.position());
            p.setInvulnerable(true);
            send(p, new AuthPayloads.State("REGISTER",
                    "Добро пожаловать! Придумайте пароль для ника \"" + name + "\" (минимум 6 символов).", ""));
        } else if (sessionValid(acc, ip)) {
            acc.lastAuth = System.currentTimeMillis();
            acc.lastIp = ip;
            save();
            p.sendSystemMessage(Component.literal("§aСессия активна — вход без пароля."));
        } else {
            pending.add(p.getUUID());
            pendingPos.put(p.getUUID(), p.position());
            p.setInvulnerable(true);
            boolean need2fa = admins.contains(name) && acc.secret2fa != null;
            send(p, new AuthPayloads.State(need2fa ? "LOGIN_2FA" : "LOGIN",
                    need2fa ? "Введите пароль и код из приложения 2FA." : "Введите пароль.", ""));
        }
    }

    private boolean sessionValid(Account acc, String ip) {
        return acc.lastIp != null && acc.lastIp.equals(ip)
                && (System.currentTimeMillis() - acc.lastAuth) < SESSION_MILLIS;
    }

    public void onLogout(ServerPlayer p) {
        pending.remove(p.getUUID());
        pendingPos.remove(p.getUUID());
    }

    public void tickAll(MinecraftServer server) {
        if (pending.isEmpty()) return;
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
            if (System.currentTimeMillis() - lastHintTick > 5000L) {
                p.sendSystemMessage(Component.literal("§e[Авторизация] §fОткройте панель входа. Без мода MinezoneAuth войти нельзя."));
            }
        }
        if (System.currentTimeMillis() - lastHintTick > 5000L) {
            lastHintTick = System.currentTimeMillis();
        }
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
        Account acc = new Account();
        acc.salt = CryptoUtil.generateSalt();
        acc.hash = CryptoUtil.hash(pass, acc.salt);
        acc.lastIp = p.getIpAddress();
        acc.lastAuth = System.currentTimeMillis();
        if (admins.contains(name)) {
            acc.secret2fa = CryptoUtil.generateTotpSecret();
            accounts.put(name, acc);
            save();
            send(p, new AuthPayloads.State("SHOW_2FA",
                    "Вы администратор — включена 2FA. Отсканируйте QR-код и введите код для подтверждения.", acc.secret2fa));
        } else {
            accounts.put(name, acc);
            save();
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
        if (!CryptoUtil.verify(s.password() == null ? "" : s.password(), acc.salt, acc.hash)) {
            send(p, new AuthPayloads.State("LOGIN", "Неверный пароль.", ""));
            return;
        }
        if (admins.contains(name)) {
            if (acc.secret2fa != null) {
                send(p, new AuthPayloads.State("LOGIN_2FA", "Введите код 2FA из приложения.", ""));
                return;
            }
            // Админ без 2FA: выдаём QR для настройки (секрет сохраним после подтверждения кодом)
            String secret = pending2fa.computeIfAbsent(name, k -> CryptoUtil.generateTotpSecret());
            send(p, new AuthPayloads.State("SHOW_2FA",
                    "Вы администратор — включена 2FA. Отсканируйте QR-код и введите код для подтверждения.", secret));
            return;
        }
        acc.lastIp = p.getIpAddress();
        acc.lastAuth = System.currentTimeMillis();
        save();
        authOk(p);
        send(p, new AuthPayloads.State("OK", "Успешный вход. Сессия активна 7 дней (на этом IP).", ""));
    }

    private void handleLogin2fa(ServerPlayer p, String name, AuthPayloads.Submit s) {
        Account acc = accounts.get(name);
        if (acc == null) {
            send(p, new AuthPayloads.State("REGISTER", "Вы ещё не зарегистрированы. Придумайте пароль.", ""));
            return;
        }
        if (!CryptoUtil.verify(s.password() == null ? "" : s.password(), acc.salt, acc.hash)) {
            send(p, new AuthPayloads.State("LOGIN_2FA", "Неверный пароль.", ""));
            return;
        }
        if (acc.secret2fa == null || !CryptoUtil.checkTotp(acc.secret2fa, s.code())) {
            send(p, new AuthPayloads.State("LOGIN_2FA", "Неверный код 2FA.", ""));
            return;
        }
        acc.lastIp = p.getIpAddress();
        acc.lastAuth = System.currentTimeMillis();
        save();
        authOk(p);
        send(p, new AuthPayloads.State("OK", "Успешный вход. Сессия активна 7 дней (на этом IP).", ""));
    }

    private void handleVerify2fa(ServerPlayer p, String name, AuthPayloads.Submit s) {
        Account acc = accounts.get(name);
        if (acc == null) {
            send(p, new AuthPayloads.State("REGISTER", "Вы ещё не зарегистрированы. Придумайте пароль.", ""));
            return;
        }
        String secret = acc.secret2fa != null ? acc.secret2fa : pending2fa.get(name);
        if (secret == null) {
            send(p, new AuthPayloads.State("LOGIN_2FA", "Нет активной настройки 2FA. Перезайдите.", ""));
            return;
        }
        boolean settingUp = acc.secret2fa == null;
        if (!CryptoUtil.checkTotp(secret, s.code())) {
            if (settingUp) {
                send(p, new AuthPayloads.State("SHOW_2FA",
                        "§cНеверный код. Проверьте время на телефоне и попробуйте ещё раз.", secret));
            } else {
                send(p, new AuthPayloads.State("LOGIN_2FA", "Неверный код 2FA.", ""));
            }
            return;
        }
        if (settingUp) {
            // Первая настройка: сохраняем подтверждённый секрет
            acc.secret2fa = secret;
            pending2fa.remove(name);
            save();
        }
        authOk(p);
        send(p, new AuthPayloads.State("OK", "2FA подтверждена! Вход защищён двухфакторной аутентификацией.", ""));
    }

    private void authOk(ServerPlayer p) {
        pending.remove(p.getUUID());
        pendingPos.remove(p.getUUID());
        p.setInvulnerable(false);
        p.sendSystemMessage(Component.literal("§aДобро пожаловать на Minezone!"));
    }

    public void resetAccount(String nick) {
        accounts.remove(nick);
        save();
    }

    private void send(ServerPlayer p, AuthPayloads.State state) {
        PacketDistributor.sendToPlayer(p, state);
    }
}
