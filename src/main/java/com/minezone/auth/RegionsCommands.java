package com.minezone.auth;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Команды государств (/region). Управляют владелец и админы мода.
 * Черновик границы рисуется у админа светящимися столбами в мире.
 */
@EventBusSubscriber(modid = MinezoneAuth.MODID, bus = EventBusSubscriber.Bus.GAME)
public final class RegionsCommands {
    private RegionsCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent e) {
        CommandDispatcher<CommandSourceStack> d = e.getDispatcher();
        d.register(Commands.literal("region")
                .then(Commands.literal("create").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(ctx -> create(ctx, ""))
                                .then(Commands.argument("color", StringArgumentType.string())
                                        .executes(ctx -> create(ctx, StringArgumentType.getString(ctx, "color"))))))
                .then(Commands.literal("point").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return ok(ctx, Regions.get().addPoint(sp, sp.blockPosition().getX(), sp.blockPosition().getZ()));
                        })
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> {
                                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                                            return ok(ctx, Regions.get().addPoint(sp,
                                                    IntegerArgumentType.getInteger(ctx, "x"),
                                                    IntegerArgumentType.getInteger(ctx, "z")));
                                        }))))
                .then(Commands.literal("rect").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("x1", IntegerArgumentType.integer())
                                        .then(Commands.argument("z1", IntegerArgumentType.integer())
                                                .then(Commands.argument("x2", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z2", IntegerArgumentType.integer())
                                                                .executes(ctx -> rect(ctx, ""))
                                                                .then(Commands.argument("color", StringArgumentType.string())
                                                                        .executes(ctx -> rect(ctx, StringArgumentType.getString(ctx, "color"))))))))))
                .then(Commands.literal("done").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .executes(ctx -> ok(ctx, Regions.get().finish(ctx.getSource().getPlayerOrException()))))
                .then(Commands.literal("cancel").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .executes(ctx -> ok(ctx, Regions.get().cancelDraft(ctx.getSource().getPlayerOrException()))))
                .then(Commands.literal("list").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .executes(ctx -> {
                            StringBuilder sb = new StringBuilder();
                            for (Regions.Region r : Regions.get().all()) {
                                if (sb.length() > 0) {
                                    sb.append("§f, ");
                                }
                                sb.append("§e").append(r.name)
                                        .append("§7 (").append(r.points.size() / 2).append(" точек, граждане: ")
                                        .append(r.citizens.size()).append(")");
                            }
                            String msg = Regions.get().all().isEmpty()
                                    ? "§7Регионов пока нет. Создайте: /region create <название>"
                                    : "§aРегионы (" + Regions.get().all().size() + "): " + sb;
                            ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
                            return 1;
                        }))
                .then(Commands.literal("delete").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .executes(ctx -> ok(ctx, Regions.get().delete(StringArgumentType.getString(ctx, "name"))))))
                .then(Commands.literal("rename").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("new", StringArgumentType.string())
                                        .executes(ctx -> ok(ctx, Regions.get().rename(
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "new")))))))
                .then(Commands.literal("color").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("color", StringArgumentType.string())
                                        .executes(ctx -> ok(ctx, Regions.get().recolor(
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "color")))))))
                .then(Commands.literal("owner").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .then(Commands.argument("name", StringArgumentType.string())
                                .then(Commands.argument("nick", StringArgumentType.string())
                                        .executes(ctx -> ok(ctx, Regions.get().setOwner(
                                                StringArgumentType.getString(ctx, "name"),
                                                StringArgumentType.getString(ctx, "nick")))))))
                .then(Commands.literal("citizen").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .then(Commands.literal("add")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .then(Commands.argument("nick", StringArgumentType.string())
                                                .executes(ctx -> ok(ctx, Regions.get().citizen(
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "nick"), true))))))
                        .then(Commands.literal("remove")
                                .then(Commands.argument("name", StringArgumentType.string())
                                        .then(Commands.argument("nick", StringArgumentType.string())
                                                .executes(ctx -> ok(ctx, Regions.get().citizen(
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "nick"), false)))))))
                .then(Commands.literal("here").requires(com.minezone.auth.api.MineZoneAccess::showRegionCommands)
                        .executes(ctx -> {
                            ServerPlayer sp = ctx.getSource().getPlayerOrException();
                            return here(ctx, sp.blockPosition().getX(), sp.blockPosition().getZ());
                        })
                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> here(ctx,
                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                IntegerArgumentType.getInteger(ctx, "z"))))))
                .then(Commands.literal("borders")
                        .then(Commands.literal("on").executes(ctx -> borders(ctx, true)))
                        .then(Commands.literal("off").executes(ctx -> borders(ctx, false)))));
    }

    private static int create(CommandContext<CommandSourceStack> ctx, String colorHex) {
        try {
            ServerPlayer sp = ctx.getSource().getPlayerOrException();
            return ok(ctx, Regions.get().startDraft(sp, StringArgumentType.getString(ctx, "name"), colorHex));
        } catch (CommandSyntaxException ex) {
            ctx.getSource().sendFailure(Component.literal("§cЧерновик доступен только игрокам."));
            return 0;
        }
    }

    private static int rect(CommandContext<CommandSourceStack> ctx, String colorHex) {
        return ok(ctx, Regions.get().rect(
                StringArgumentType.getString(ctx, "name"),
                IntegerArgumentType.getInteger(ctx, "x1"),
                IntegerArgumentType.getInteger(ctx, "z1"),
                IntegerArgumentType.getInteger(ctx, "x2"),
                IntegerArgumentType.getInteger(ctx, "z2"),
                colorHex));
    }

    private static int here(CommandContext<CommandSourceStack> ctx, int x, int z) {
        Regions.Region r = Regions.get().regionAt(x, z);
        String msg = r == null
                ? "§7В точке (" + x + "," + z + ") нет территории государства."
                : "§aТерритория в точке (" + x + "," + z + "): §e" + r.name
                + "§a. Владелец: " + (r.owner.isEmpty() ? "§7—" : "§e" + r.owner)
                + "§a. Граждане (" + r.citizens.size() + "): §e" + String.join("§f, §e", r.citizens);
        ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }

    private static int borders(CommandContext<CommandSourceStack> ctx, boolean on) {
        try {
            ServerPlayer sp = ctx.getSource().getPlayerOrException();
            if (Regions.clientHas(sp, AuthPayloads.RegionBorders.TYPE)) {
                PacketDistributor.sendToPlayer(sp, new AuthPayloads.RegionBorders(on));
            } else {
                sp.sendSystemMessage(Component.literal("§cОбновите мод — эта команда доступна в v1.1.3+."));
            }
        } catch (CommandSyntaxException ex) {
            ctx.getSource().sendFailure(Component.literal("§cКоманда для игроков."));
            return 0;
        }
        return 1;
    }

    private static int ok(CommandContext<CommandSourceStack> ctx, String msg) {
        ctx.getSource().sendSuccess(() -> Component.literal(msg), false);
        return 1;
    }
}
