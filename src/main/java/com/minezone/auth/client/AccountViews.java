package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import com.mojang.blaze3d.platform.NativeImage;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.neoforge.network.PacketDistributor;

final class AccountViews {
    private static final String FACTORIES = "ru.minezone.uikit.client.account.AccountScreens";
    private static WeakReference<Screen> authScreen = new WeakReference<>(null);
    private static WeakReference<Screen> migrationScreen = new WeakReference<>(null);
    private static WeakReference<Screen> regionMap = new WeakReference<>(null);

    private AccountViews() {}

    static void handleAuth(Minecraft mc, AuthPayloads.State state) {
        if (state.mode().equals("OK")) {
            if (isActive(mc, authScreen)) mc.setScreen(null);
            return;
        }

        boolean[][] qr = state.mode().equals("SHOW_2FA") ? qrFor(mc, state.secret()) : new boolean[0][];
        String submitMode = state.mode().equals("SHOW_2FA") ? "VERIFY_2FA" : state.mode();
        Consumer<List<String>> submit = values -> PacketDistributor.sendToServer(new AuthPayloads.Submit(
                submitMode, values.get(0), values.get(1), values.get(2)));
        Screen screen = create("auth",
                new Class<?>[] {String.class, String.class, String.class, boolean[][].class, Consumer.class},
                state.mode(), state.message(), state.secret(), qr, submit);
        if (screen == null) screen = new AuthScreen(state, qr, submit);
        authScreen = new WeakReference<>(screen);
        mc.setScreen(screen);
    }

    private static boolean[][] qrFor(Minecraft mc, String secret) {
        String name = mc.getUser() == null ? null : mc.getUser().getName();
        if (name == null || name.isBlank()) name = "Player";
        var matrix = QrUtil.generate("otpauth://totp/Minezone:" + name + "?secret=" + secret
                + "&issuer=Minezone&digits=6&period=30");
        if (matrix == null) return new boolean[0][];

        boolean[][] rows = new boolean[matrix.getHeight()][matrix.getWidth()];
        for (int y = 0; y < rows.length; y++) {
            for (int x = 0; x < rows[y].length; x++) rows[y][x] = matrix.get(x, y);
        }
        return rows;
    }

    static void showMigration(Minecraft mc, String address, String message) {
        if (isActive(mc, migrationScreen)) return;

        String target = address == null ? "" : address;
        String instructions = message == null ? "" : message;
        Runnable copy = () -> mc.keyboardHandler.setClipboard(target);
        Runnable leave = () -> {
            if (mc.getConnection() != null) {
                mc.getConnection().getConnection().disconnect(Component.literal("Выход в список серверов"));
            }
        };
        Screen screen = create("migration",
                new Class<?>[] {String.class, String.class, Runnable.class, Runnable.class},
                target, instructions, copy, leave);
        if (screen == null) screen = new MigrationScreen(target, instructions, copy, leave);
        migrationScreen = new WeakReference<>(screen);
        mc.setScreen(screen);
    }

    static boolean showRegionMap(Minecraft mc, List<AuthPayloads.RegionInfo> regions) {
        List<Map.Entry<Integer, List<Integer>>> boundaries = regions.stream()
                .map(region -> Map.entry(region.color(), List.copyOf(region.points())))
                .toList();
        Screen screen = create("regionMap",
                new Class<?>[] {Supplier.class, List.class, IntFunction.class,
                        BiConsumer.class, BiConsumer.class, Consumer.class},
                (Supplier<Map.Entry<String, List<Integer>>>) () -> {
                    var current = ClientRegions.currentDraft();
                    return current == null ? null : Map.entry(current.name(), current.points());
                },
                boundaries,
                (IntFunction<Map.Entry<ScreenRectangle, NativeImage>>) AccountViews::sampleTerrain,
                (BiConsumer<Integer, Integer>) (x, z) -> sendPoint(x, z, false),
                (BiConsumer<Integer, Integer>) (x, z) -> sendPoint(x, z, true),
                (Consumer<String>) action -> PacketDistributor.sendToServer(new AuthPayloads.RegionAction(action)));
        if (screen == null) return false;
        regionMap = new WeakReference<>(screen);
        mc.setScreen(screen);
        return true;
    }

    private static void sendPoint(int x, int z, boolean remove) {
        PacketDistributor.sendToServer(new AuthPayloads.RegionPoint(x, z, remove));
    }

    static boolean isRegionMapOpen(Minecraft mc) {
        return isActive(mc, regionMap);
    }

    private static boolean isActive(Minecraft mc, WeakReference<Screen> reference) {
        return mc.screen != null && mc.screen == reference.get();
    }

    private static Screen create(String name, Class<?>[] types, Object... args) {
        try {
            Class<?> factories = Class.forName(FACTORIES);
            return (Screen) factories.getMethod(name, types).invoke(null, args);
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (ReflectiveOperationException | LinkageError | ClassCastException incompatible) {
            // Never log a factory exception or its arguments. The auth form carries a 2FA secret.
            MinezoneAuth.LOGGER.warn("MineZone UI Kit could not open {} ({})", name,
                    incompatible.getClass().getSimpleName());
            return null;
        }
    }

    /** Sample the loaded client world in the same colors and scale as the region editor. */
    private static Map.Entry<ScreenRectangle, NativeImage> sampleTerrain(int zoom) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (mc.player == null || level == null) {
            return null;
        }
        BlockPos p = mc.player.blockPosition();
        // Реальный радиус загруженных чанков (по настройкам клиента)
        int viewChunks = 6;
        for (int r = 2; r <= 32; r++) {
            if (!level.hasChunk((p.getX() >> 4) + r, p.getZ() >> 4)
                    || !level.hasChunk(p.getX() >> 4, (p.getZ() >> 4) + r)) {
                break;
            }
            viewChunks = r;
        }
        int half = Math.min(zoom * 256, Math.max(96, viewChunks * 16 - 8));
        int areaMinX = p.getX() - half;
        int areaMinZ = p.getZ() - half;
        int areaBlocks = half * 2;
        int factor = 2; // сглаживание: 1 пиксель = factor×factor блоков
        int size = areaBlocks / factor;
        NativeImage img = new NativeImage(size, size, false);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        try {
            for (int dx = 0; dx < size; dx++) {
                for (int dz = 0; dz < size; dz++) {
                    int bx0 = areaMinX + dx * factor;
                    int bz0 = areaMinZ + dz * factor;
                    int rSum = 0, gSum = 0, bSum = 0, cnt = 0;
                    for (int ox = 0; ox < factor; ox++) {
                        for (int oz = 0; oz < factor; oz++) {
                            int bx = bx0 + ox, bz = bz0 + oz;
                            if (!level.hasChunk(bx >> 4, bz >> 4)) {
                                continue;
                            }
                            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING, bx, bz);
                            pos.set(bx, y, bz);
                            BlockState st = level.getBlockState(pos);
                            int rgb;
                            int tint = mc.getBlockColors().getColor(st, level, pos, 0);
                            if (tint != -1 && tint != 0xFFFFFFFF) {
                                rgb = tint;
                            } else {
                                rgb = st.getMapColor(level, pos).col;
                            }
                            float f = Math.max(0.62f, Math.min(1.18f, 0.72f + (y - 62) * 0.0032f));
                            rSum += Math.min(255, (int) (((rgb >> 16) & 0xFF) * f));
                            gSum += Math.min(255, (int) (((rgb >> 8) & 0xFF) * f));
                            bSum += Math.min(255, (int) ((rgb & 0xFF) * f));
                            cnt++;
                        }
                    }
                    int r, g, b;
                    if (cnt == 0) {
                        r = 30;
                        g = 42;
                        b = 56; // неразведанная вода
                    } else {
                        r = rSum / cnt;
                        g = gSum / cnt;
                        b = bSum / cnt;
                    }
                    img.setPixelRGBA(dx, dz, (0xFF << 24) | (b << 16) | (g << 8) | r);
                }
            }
        } catch (Throwable t) {
            MinezoneAuth.LOGGER.warn("Minezone: не удалось построить фон карты", t);
            img.close();
            return null;
        }
        return Map.entry(new ScreenRectangle(areaMinX, areaMinZ, areaBlocks, areaBlocks), img);
    }
}
