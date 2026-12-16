package com.minezone.auth;

import com.minezone.auth.storage.StorageGuard;
import com.minezone.auth.api.MineZoneAccess;
import com.minezone.auth.storage.RegionStore;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Государства: ломаные границы-полигоны с гражданством и чат-тегами.
 * Данные — config/minezoneauth/regions.db. Роли владельца и администраторов проверяет MinezoneAuth.
 * Отрисовка: JourneyMap (официальный server-overlay API), BlueMap (онлайн-карта),
 * у игроков — светящиеся стены в мире (клавиша B) и уведомления о входе на территорию.
 */
public final class Regions {
    public static final int MAX_POINTS = 64;
    private static final int[] PALETTE = {
            0xFFFF5555, 0xFF55AAFF, 0xFF55FF55, 0xFFFFAA00,
            0xFFFF55FF, 0xFF00FFFF, 0xFFAAFF55, 0xFFFF9955};

    private static final String SAVE_ERROR = "§cРегион не сохранён. Проверьте журнал сервера.";
    private static Regions INSTANCE;

    public static synchronized Regions get() {
        if (INSTANCE == null) {
            INSTANCE = new Regions();
        }
        return INSTANCE;
    }

    public static synchronized void shutdown() {
        INSTANCE = null;
    }

    /** Регион-государство. */
    public static final class Region {
        public final String name;
        public final int color;
        public final String owner;
        public final List<String> citizens;
        public final List<Integer> points; // x0, z0, x1, z1, ...

        public Region(String name, int color, String owner, List<String> citizens, List<Integer> points) {
            this.name = name;
            this.color = color;
            this.owner = owner;
            this.citizens = List.copyOf(citizens);
            this.points = List.copyOf(points);
        }
    }

    /** Незавершённый черновик границы. */
    public static final class Draft {
        public String name = "";
        public int color = 0xFFFFFF55;
        public final List<Integer> points = new ArrayList<>();
    }

    private final RegionStore store;
    private volatile List<Region> regions;
    private final Map<UUID, Draft> drafts = new HashMap<>();
    private final Map<UUID, String> lastRegion = new HashMap<>();
    private int tickCounter = 0;

    private Regions() {
        try {
            var dir = FMLPaths.CONFIGDIR.get().resolve("minezoneauth");
            StorageGuard.verifyBeforeOpen(dir);
            store = new RegionStore(dir);
            regions = store.load();
        } catch (IOException ex) {
            throw new UncheckedIOException("Minezone: не удалось открыть хранилище регионов", ex);
        }
        MinezoneAuth.LOGGER.info("Minezone: регионов загружено: {}", regions.size());
    }

    private boolean persist(List<Region> updated) {
        try {
            store.save(updated);
        } catch (IOException ex) {
            MinezoneAuth.LOGGER.error("Minezone: не удалось сохранить regions.db", ex);
            return false;
        }
        regions = List.copyOf(updated);
        onChanged();
        return true;
    }

    private boolean addRegion(Region region) {
        var updated = new ArrayList<>(regions);
        updated.add(region);
        return persist(updated);
    }

    private boolean replaceRegion(Region current, Region updated) {
        var snapshot = new ArrayList<>(regions);
        snapshot.set(snapshot.indexOf(current), updated);
        return persist(snapshot);
    }

    public List<Region> all() {
        return regions;
    }

    public Region byName(String name) {
        for (Region r : regions) {
            if (r.name.equalsIgnoreCase(name)) {
                return r;
            }
        }
        return null;
    }

    /** Право управлять регионами: консоль/опы, владелец и админы мода. */
    public boolean canManage(CommandSourceStack src) {
        return MineZoneAccess.showRegionCommands(src);
    }

    // ---------- геометрия ----------

    /** Регион, в котором находится точка (x, z), или null. */
    public Region regionAt(double x, double z) {
        for (Region r : regions) {
            if (r.points.size() >= 6 && inside(r.points, x, z)) {
                return r;
            }
        }
        return null;
    }

    private boolean inside(List<Integer> pts, double x, double z) {
        boolean in = false;
        int n = pts.size() / 2;
        for (int i = 0, j = n - 1; i < n; j = i++) {
            double xi = pts.get(i * 2), zi = pts.get(i * 2 + 1);
            double xj = pts.get(j * 2), zj = pts.get(j * 2 + 1);
            if (((zi > z) != (zj > z)) && (x < (xj - xi) * (z - zi) / (zj - zi) + xi)) {
                in = !in;
            }
        }
        return in;
    }

    public static int parseColor(String hex, int def) {
        try {
            String h = hex == null ? "" : hex.trim();
            if (h.startsWith("#")) {
                h = h.substring(1);
            }
            if (h.length() == 6) {
                h = "FF" + h;
            }
            if (h.length() != 8) {
                return def;
            }
            return (int) Long.parseLong(h, 16);
        } catch (Exception e) {
            return def;
        }
    }

    private int nextColor() {
        return PALETTE[regions.size() % PALETTE.length];
    }

    // ---------- черновик ----------

    public String startDraft(ServerPlayer sp, String name, String colorHex) {
        if (name.length() > 32) {
            return "§cСлишком длинное название (максимум 32 символа).";
        }
        if (byName(name) != null) {
            return "§cРегион с таким названием уже есть.";
        }
        Draft d = new Draft();
        d.name = name;
        d.color = (colorHex == null || colorHex.isEmpty()) ? nextColor() : parseColor(colorHex, nextColor());
        drafts.put(sp.getUUID(), d);
        sendDraft(sp);
        return "§aЧерновик региона §e" + name + "§a создан. Ставьте точки (§e/region point§a — под ногами или §e/region point <x> <z>§a), затем §e/region done§a. Отмена — §e/region cancel§a. Прямоугольник сразу: §e/region rect <название> <x1> <z1> <x2> <z2>§a.";
    }

    public String addPoint(ServerPlayer sp, int x, int z) {
        Draft d = drafts.get(sp.getUUID());
        if (d == null) {
            return "§cНет черновика. Сначала: /region create <название>.";
        }
        if (d.points.size() / 2 >= MAX_POINTS) {
            return "§cСлишком много точек (максимум " + MAX_POINTS + ").";
        }
        d.points.add(x);
        d.points.add(z);
        sendDraft(sp);
        return "§aТочка " + (d.points.size() / 2) + ": (" + x + ", " + z + "). §e/region done§a — завершить.";
    }

    public String finish(ServerPlayer sp) {
        Draft d = drafts.get(sp.getUUID());
        if (d == null) {
            return "§cНет черновика. Сначала: /region create <название>.";
        }
        int n = d.points.size() / 2;
        if (n < 3) {
            return "§cНужно минимум 3 точки. Поставлено: " + n + ".";
        }
        var r = new Region(d.name, d.color, sp.getGameProfile().getName(), List.of(), d.points);
        if (!addRegion(r)) return SAVE_ERROR;
        drafts.remove(sp.getUUID());
        sendDraft(sp);
        return "§aРегион §e" + r.name + "§a создан (" + n + " точек)! Границы видны на JourneyMap, онлайн-карте BlueMap и в мире (клавиша §eB§a).";
    }

    public String cancelDraft(ServerPlayer sp) {
        if (drafts.remove(sp.getUUID()) == null) {
            return "§eНет активного черновика.";
        }
        sendDraft(sp);
        return "§eЧерновик отменён.";
    }

    /** Точка по клику в режиме выделения (ПКМ — добавить, ЛКМ — убрать последнюю). */
    public void pointByClick(ServerPlayer sp, int x, int z, boolean remove) {
        if (!MineZoneAccess.allowed(sp, MineZoneAccess.REGIONS_MANAGE)) return;
        Draft d = drafts.get(sp.getUUID());
        if (d == null) {
            sp.sendSystemMessage(Component.literal("§cНет активного черновика границы: /region create \"Название\"."));
            return;
        }
        if (remove) {
            if (!d.points.isEmpty()) {
                d.points.remove(d.points.size() - 1);
                d.points.remove(d.points.size() - 1);
            }
        } else {
            if (d.points.size() / 2 >= MAX_POINTS) {
                sp.sendSystemMessage(Component.literal("§cМаксимум " + MAX_POINTS + " точек."));
                return;
            }
            d.points.add(x);
            d.points.add(z);
        }
        sendDraft(sp);
    }

    /** Действие из экрана-редактора карты: "done" — завершить, "cancel" — отменить. */
    public void regionAction(ServerPlayer sp, String action) {
        if (!MineZoneAccess.allowed(sp, MineZoneAccess.REGIONS_MANAGE)) return;
        switch (action) {
            case "done" -> sp.sendSystemMessage(Component.literal(finish(sp)));
            case "cancel" -> sp.sendSystemMessage(Component.literal(cancelDraft(sp)));
            default -> {
            }
        }
    }

    public String rect(String name, int x1, int z1, int x2, int z2, String colorHex) {
        if (name.length() > 32) {
            return "§cСлишком длинное название (максимум 32 символа).";
        }
        if (byName(name) != null) {
            return "§cРегион с таким названием уже есть.";
        }
        int color = (colorHex == null || colorHex.isEmpty()) ? nextColor() : parseColor(colorHex, nextColor());
        var r = new Region(name, color, "", List.of(), List.of(x1, z1, x2, z1, x2, z2, x1, z2));
        if (!addRegion(r)) return SAVE_ERROR;
        return "§aПрямоугольный регион §e" + name + "§a создан: (" + x1 + "," + z1 + ") → (" + x2 + "," + z2 + ").";
    }

    // ---------- управление ----------

    public String delete(String name) {
        Region r = byName(name);
        if (r == null) {
            return "§cРегион не найден.";
        }
        var updated = new ArrayList<>(regions);
        updated.remove(r);
        if (!persist(updated)) return SAVE_ERROR;
        return "§aРегион §e" + name + "§a удалён.";
    }

    public String rename(String name, String newName) {
        Region r = byName(name);
        if (r == null) {
            return "§cРегион не найден.";
        }
        if (newName.length() > 32) {
            return "§cСлишком длинное название (максимум 32 символа).";
        }
        if (byName(newName) != null) {
            return "§cРегион с таким названием уже есть.";
        }
        if (!replaceRegion(r, new Region(newName, r.color, r.owner, r.citizens, r.points))) return SAVE_ERROR;
        return "§aРегион переименован: §e" + name + " §a→ §e" + newName + "§a.";
    }

    public String recolor(String name, String hex) {
        Region r = byName(name);
        if (r == null) {
            return "§cРегион не найден.";
        }
        var updated = new Region(r.name, parseColor(hex, r.color), r.owner, r.citizens, r.points);
        if (!replaceRegion(r, updated)) return SAVE_ERROR;
        return "§aЦвет региона §e" + name + "§a обновлён.";
    }

    public String setOwner(String name, String nick) {
        Region r = byName(name);
        if (r == null) {
            return "§cРегион не найден.";
        }
        if (!replaceRegion(r, new Region(r.name, r.color, nick, r.citizens, r.points))) return SAVE_ERROR;
        return "§aВладелец региона §e" + name + "§a: §e" + nick + "§a.";
    }

    public String citizen(String name, String nick, boolean add) {
        Region r = byName(name);
        if (r == null) {
            return "§cРегион не найден.";
        }
        var citizens = new ArrayList<>(r.citizens);
        boolean present = citizens.stream().anyMatch(c -> c.equalsIgnoreCase(nick));
        if (add) {
            if (present) {
                return "§e" + nick + "§e уже гражданин этого региона.";
            }
            citizens.add(nick);
        } else {
            if (!present) {
                return "§e" + nick + "§e не гражданин этого региона.";
            }
            citizens.removeIf(c -> c.equalsIgnoreCase(nick));
        }
        if (!replaceRegion(r, new Region(r.name, r.color, r.owner, citizens, r.points))) return SAVE_ERROR;
        return add
                ? "§aИгрок §e" + nick + "§a стал гражданином региона §e" + name + "§a."
                : "§aИгрок §e" + nick + "§a больше не гражданин региона §e" + name + "§a.";
    }

    // ---------- сеть и события ----------

    public void onLogin(ServerPlayer sp) {
        sendAll(sp);
        sendDraft(sp);
        JourneyMapRegions.pushTo(sp);
    }

    public void onLogout(ServerPlayer sp) {
        UUID id = sp.getUUID();
        lastRegion.remove(id);
        drafts.remove(id);
    }

    public void tick(MinecraftServer server) {
        if (regions.isEmpty()) {
            return;
        }
        if (++tickCounter < 10) {
            return;
        }
        tickCounter = 0;
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            if (AuthManager.get().isPending(sp.getUUID())) {
                continue;
            }
            Region r = sp.level().dimension() == Level.OVERWORLD
                    ? regionAt(sp.blockPosition().getX(), sp.blockPosition().getZ())
                    : null;
            String name = r == null ? "" : r.name;
            String prev = lastRegion.put(sp.getUUID(), name);
            if (!name.equals(prev) && clientHas(sp, AuthPayloads.RegionEnter.TYPE)) {
                PacketDistributor.sendToPlayer(sp, new AuthPayloads.RegionEnter(name, r == null ? 0 : r.color));
            }
        }
    }

    /** Чат-тег гражданства: [Название] цветом региона (владельцу и гражданам). */
    public Component chatTag(ServerPlayer sp) {
        String n = sp.getGameProfile().getName();
        for (Region r : regions) {
            if (r.owner.equalsIgnoreCase(n)) {
                return tag(r);
            }
            for (String c : r.citizens) {
                if (c.equalsIgnoreCase(n)) {
                    return tag(r);
                }
            }
        }
        return null;
    }

    private Component tag(Region r) {
        return Component.literal("[" + r.name + "] ")
                .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(r.color & 0xFFFFFF)));
    }

    private void onChanged() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                sendAll(sp);
            }
        }
        JourneyMapRegions.pushAll();
        BlueMapRegions.update();
    }

    private void sendAll(ServerPlayer sp) {
        if (UpdateWarnings.awaitingUpgrade(sp) || !clientHas(sp, AuthPayloads.RegionList.TYPE)) {
            return;
        }
        List<AuthPayloads.RegionInfo> infos = new ArrayList<>();
        for (Region r : regions) {
            infos.add(new AuthPayloads.RegionInfo(r.name, r.color, r.owner,
                    new ArrayList<>(r.citizens), new ArrayList<>(r.points)));
        }
        PacketDistributor.sendToPlayer(sp, new AuthPayloads.RegionList(infos));
    }

    private void sendDraft(ServerPlayer sp) {
        if (UpdateWarnings.awaitingUpgrade(sp) || !clientHas(sp, AuthPayloads.RegionDraft.TYPE)) {
            return;
        }
        Draft d = drafts.get(sp.getUUID());
        PacketDistributor.sendToPlayer(sp, d == null
                ? new AuthPayloads.RegionDraft("", 0, List.of())
                : new AuthPayloads.RegionDraft(d.name, d.color, new ArrayList<>(d.points)));
    }

    /** Есть ли у клиента пакет (старые клиенты не знают пакеты регионов). */
    public static boolean clientHas(ServerPlayer sp, CustomPacketPayload.Type<?> type) {
        try {
            return NetworkRegistry.hasChannel(sp.connection, type.id());
        } catch (Throwable t) {
            return true;
        }
    }
}
