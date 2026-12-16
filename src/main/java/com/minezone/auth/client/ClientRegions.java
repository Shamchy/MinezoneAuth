package com.minezone.auth.client;

import com.minezone.auth.AuthPayloads;
import com.minezone.auth.MinezoneAuth;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * Клиентская часть государств: хранение регионов, стены-границы в мире
 * (по умолчанию ВЫКЛЮЧЕНЫ: клавиша B или /region borders on|off), уведомления
 * о входе на территорию, режим выделения границы кликами (ПКМ — точка, ЛКМ — убрать).
 */
@EventBusSubscriber(modid = MinezoneAuth.MODID, value = Dist.CLIENT, bus = EventBusSubscriber.Bus.GAME)
public final class ClientRegions {
    // Check here: loading JmOverlays itself requires JourneyMap API classes.
    private static boolean journeyMap = ModList.get().isLoaded("journeymap");

    private static void withJourneyMap(Runnable update) {
        if (!journeyMap) return;
        try {
            update.run();
        } catch (LinkageError incompatible) {
            journeyMap = false;
            MinezoneAuth.LOGGER.warn("JourneyMap API unavailable. Using built-in region controls.", incompatible);
        }
    }

    private static boolean xaeroWorldMap = ModList.get().isLoaded("xaeroworldmap");
    private static boolean xaeroMinimap = ModList.get().isLoaded("xaerominimap");

    private static void refreshXaeroRegions() {
        if (regions.isEmpty() || !xaeroWorldMap && !xaeroMinimap) {
            XaeroRegionLayer.INSTANCE.replace(List.of());
        } else {
            XaeroRegionLayer.INSTANCE.replace(regions.stream()
                    .filter(region -> region.points().size() >= 6 && region.points().size() % 2 == 0)
                    .map(region -> new XaeroRegionLayer.Polygon(region.name(), region.color(), region.points()))
                    .toList());
        }
        if (xaeroWorldMap) {
            try {
                XaeroWorldMapRegions.refresh();
            } catch (LinkageError incompatible) {
                xaeroWorldMap = false;
                MinezoneAuth.LOGGER.warn("Could not refresh the MineZone region overlay in Xaero World Map", incompatible);
            } catch (RuntimeException refreshFailed) {
                MinezoneAuth.LOGGER.debug("Xaero World Map could not refresh its current region layer", refreshFailed);
            }
        }
        if (xaeroMinimap) {
            try {
                XaeroMinimapRegions.refresh();
            } catch (LinkageError incompatible) {
                xaeroMinimap = false;
                MinezoneAuth.LOGGER.warn("Could not refresh the MineZone region overlay in Xaero Minimap", incompatible);
            } catch (RuntimeException refreshFailed) {
                MinezoneAuth.LOGGER.debug("Xaero Minimap could not refresh its current region layer", refreshFailed);
            }
        }
    }

    private static final List<AuthPayloads.RegionInfo> regions = new ArrayList<>();
    private static AuthPayloads.RegionDraft draft = null;
    /** Стены границ в мире. По умолчанию скрыты (B или /region borders on). */
    public static boolean visible = false;

    /** Полупрозрачные стены границ (цвет региона, альфа ~27%). */
    private static final RenderType WALL = RenderType.create("minezone_region_wall",
            DefaultVertexFormat.POSITION_COLOR, VertexFormat.Mode.QUADS, 4096, false, false,
            RenderType.CompositeState.builder()
                    .setShaderState(RenderStateShard.POSITION_COLOR_SHADER)
                    .setTransparencyState(RenderStateShard.TRANSLUCENT_TRANSPARENCY)
                    .setCullState(RenderStateShard.NO_CULL)
                    .setDepthTestState(RenderStateShard.LEQUAL_DEPTH_TEST)
                    .setWriteMaskState(RenderStateShard.COLOR_WRITE)
                    .createCompositeState(false));

    private ClientRegions() {
    }

    public static void handleRegionList(AuthPayloads.RegionList list) {
        regions.clear();
        regions.addAll(list.regions());
        refreshXaeroRegions();
        withJourneyMap(() -> {
            JmOverlays.update(regions);
            JmRegionEditor.ensure();
        });
    }

    @SubscribeEvent
    public static void onLoggingOut(ClientPlayerNetworkEvent.LoggingOut event) {
        regions.clear();
        draft = null;
        refreshXaeroRegions();
        withJourneyMap(() -> {
            JmOverlays.update(regions);
            JmRegionEditor.updateDraft(null);
        });
    }

    public static AuthPayloads.RegionDraft currentDraft() {
        return draft;
    }

    public static void handleRegionEnter(AuthPayloads.RegionEnter e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        int rgb = e.color() & 0xFFFFFF;
        Component msg = e.name().isEmpty()
                ? Component.literal("Вы покинули территорию государства.")
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0xAAAAAA)))
                : Component.literal("Вы вступили на земли " + e.name() + "!")
                        .withStyle(Style.EMPTY.withColor(TextColor.fromRgb(rgb)));
        mc.player.displayClientMessage(msg, false);
    }

    public static void handleRegionDraft(AuthPayloads.RegionDraft d) {
        draft = (d.name().isEmpty() && d.points().isEmpty()) ? null : d;
        Minecraft mc = Minecraft.getInstance();
        if (draft == null) {
            withJourneyMap(() -> {
                JmRegionEditor.updateDraft(null);
                JmRegionEditor.closeIfActive();
            });
            if (AccountViews.isRegionMapOpen(mc)) {
                mc.setScreen(null);
            }
            return;
        }
        withJourneyMap(() -> {
            JmRegionEditor.ensure();
            JmRegionEditor.updateDraft(draft);
        });
        if (AccountViews.isRegionMapOpen(mc)) return;

        // Новый черновик без JourneyMap можно открыть в редакторе UI Kit.
        boolean useJourney = journeyMap && MapPresentation.current() != MapPresentation.XAERO;
        if (draft.points().isEmpty() && mc.screen == null && !useJourney
                && AccountViews.showRegionMap(mc, regions)) {
            return;
        }
        if (mc.player != null) {
            String how = useJourney
                    ? "§aКлавиша J§e — карта JourneyMap: §aЛКМ§e — точка, §aПКМ§e — убрать последнюю, кнопки ✔/✖ в тулбаре карты"
                    : "§aПКМ§e — точка, §aЛКМ§e — убрать последнюю, §a/rmap§e — карта";
            mc.player.displayClientMessage(Component.literal(
                    "§eГраница: §fточек " + (draft.points().size() / 2)
                            + "§e. " + how
                            + ". §a/region done§e — завершить, §a/region cancel§e — отмена"), true);
        }
    }

    /** Клиентская команда /rmap — открыть редактор границы на карте. */
    @SubscribeEvent
    public static void onClientCommands(RegisterClientCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("rmap").executes(ctx -> {
            Minecraft mc = Minecraft.getInstance();
            if (draft == null) {
                if (mc.player != null) {
                    mc.player.displayClientMessage(Component.literal(
                            "§cНет активного черновика: /region create \"Название\"."), true);
                }
            } else if (!AccountViews.showRegionMap(mc, regions) && mc.player != null) {
                mc.player.displayClientMessage(Component.literal(
                        "§eДля карты границ нужен MineZone UI Kit. §aПКМ§e — добавить точку, "
                                + "§aЛКМ§e — убрать, §a/region done§e — завершить, §a/region cancel§e — отмена."), true);
            }
            return 1;
        }));
    }

    /** Включить/выключить стены границ (по команде /region borders или клавише B). */
    public static void setBorders(boolean on) {
        visible = on;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal("§7[Minezone] Границы государств: "
                    + (visible ? "§aпоказаны" : "§cскрыты")), true);
        }
    }

    /** Режим выделения: ПКМ по блоку — добавить точку (клик блокируется). */
    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || draft == null) {
            return;
        }
        if (e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        e.setCanceled(true);
        PacketDistributor.sendToServer(new AuthPayloads.RegionPoint(
                e.getPos().getX(), e.getPos().getZ(), false));
    }

    /** Режим выделения: ЛКМ по блоку — убрать последнюю точку (клик блокируется). */
    @SubscribeEvent
    public static void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock e) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || draft == null) {
            return;
        }
        if (e.getHand() != InteractionHand.MAIN_HAND) {
            return;
        }
        e.setCanceled(true);
        PacketDistributor.sendToServer(new AuthPayloads.RegionPoint(
                e.getPos().getX(), e.getPos().getZ(), true));
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            return;
        }
        if (!visible && draft == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.getCameraEntity() == null) {
            return;
        }
        Vec3 cam = e.getCamera().getPosition();
        PoseStack stack = e.getPoseStack();
        stack.pushPose();
        stack.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f pose = stack.last().pose();
        VertexConsumer buf = mc.renderBuffers().bufferSource().getBuffer(WALL);
        double px = mc.getCameraEntity().getX(), pz = mc.getCameraEntity().getZ();
        if (visible) {
            for (AuthPayloads.RegionInfo r : regions) {
                int n = r.points().size() / 2;
                if (n < 3) {
                    continue;
                }
                double cx = 0, cz = 0;
                for (int i = 0; i < n; i++) {
                    cx += r.points().get(i * 2);
                    cz += r.points().get(i * 2 + 1);
                }
                cx /= n;
                cz /= n;
                if ((cx - px) * (cx - px) + (cz - pz) * (cz - pz) > 1024.0 * 1024.0) {
                    continue;
                }
                int rgb = r.color() & 0xFFFFFF;
                int red = (rgb >> 16) & 0xFF, green = (rgb >> 8) & 0xFF, blue = rgb & 0xFF;
                for (int i = 0; i < n; i++) {
                    int j = (i + 1) % n;
                    wall(buf, pose, r.points().get(i * 2), r.points().get(i * 2 + 1),
                            r.points().get(j * 2), r.points().get(j * 2 + 1), red, green, blue, 70);
                }
            }
        }
        if (draft != null) {
            List<Integer> pts = draft.points();
            for (int i = 0; i < pts.size(); i += 2) {
                beam(buf, pose, pts.get(i), pts.get(i + 1));
            }
            for (int i = 0; i + 4 <= pts.size(); i += 2) {
                wall(buf, pose, pts.get(i), pts.get(i + 1), pts.get(i + 2), pts.get(i + 3),
                        255, 220, 60, 45);
            }
        }
        stack.popPose();
    }

    private static void wall(VertexConsumer buf, Matrix4f pose,
                             double x1, double z1, double x2, double z2, int r, int g, int b, int a) {
        double y0 = -64, y1 = 320;
        buf.addVertex(pose, (float) x1, (float) y0, (float) z1).setColor(r, g, b, a);
        buf.addVertex(pose, (float) x2, (float) y0, (float) z2).setColor(r, g, b, a);
        buf.addVertex(pose, (float) x2, (float) y1, (float) z2).setColor(r, g, b, a);
        buf.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(r, g, b, a);
    }

    private static void beam(VertexConsumer buf, Matrix4f pose, int x, int z) {
        double y0 = -64, y1 = 320, w = 0.2;
        buf.addVertex(pose, (float) (x - w), (float) y0, (float) z).setColor(255, 220, 60, 230);
        buf.addVertex(pose, (float) (x + w), (float) y0, (float) z).setColor(255, 220, 60, 230);
        buf.addVertex(pose, (float) (x + w), (float) y1, (float) z).setColor(255, 220, 60, 230);
        buf.addVertex(pose, (float) (x - w), (float) y1, (float) z).setColor(255, 220, 60, 230);
        buf.addVertex(pose, (float) x, (float) y0, (float) (z - w)).setColor(255, 220, 60, 230);
        buf.addVertex(pose, (float) x, (float) y0, (float) (z + w)).setColor(255, 220, 60, 230);
        buf.addVertex(pose, (float) x, (float) y1, (float) (z + w)).setColor(255, 220, 60, 230);
        buf.addVertex(pose, (float) x, (float) y1, (float) (z - w)).setColor(255, 220, 60, 230);
    }
}
