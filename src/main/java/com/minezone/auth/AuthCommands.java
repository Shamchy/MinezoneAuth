package com.minezone.auth;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.minezone.auth.api.MineZoneAccess;
import com.minezone.auth.early.SyncTracker;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.io.IOException;

@EventBusSubscriber(modid = MinezoneAuth.MODID, bus = EventBusSubscriber.Bus.GAME)
public final class AuthCommands {
    private AuthCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mzupdate")
                .then(Commands.literal("windows")
                        .then(Commands.argument("confirmation", StringArgumentType.word())
                                .executes(ctx -> UpdateWarnings.confirm(ctx.getSource().getPlayerOrException(),
                                        StringArgumentType.getString(ctx, "confirmation"))))));
        e.getDispatcher().register(Commands.literal("mzauth")
                .requires(src -> src.hasPermission(2))
                .then(Commands.literal("storage").executes(ctx -> showStorage(ctx.getSource())))
                .then(Commands.literal("mods")
                        .executes(ctx -> showMods(ctx.getSource(), null))
                        .then(Commands.argument("nick", StringArgumentType.word())
                                .executes(ctx -> showMods(ctx.getSource(), StringArgumentType.getString(ctx, "nick")))))
                .then(Commands.literal("reset")
                        .then(Commands.argument("nick", StringArgumentType.word())
                                .executes(ctx -> {
                                    String nick = StringArgumentType.getString(ctx, "nick");
                                    var source = ctx.getSource();
                                    String failure = AuthManager.get().resetAccount(source.getServer(), nick,
                                            isServerConsole(source));
                                    if (failure != null) {
                                        source.sendFailure(Component.literal(failure));
                                        return 0;
                                    }
                                    ctx.getSource().sendSuccess(
                                            () -> Component.literal("§aАккаунт §e" + nick + "§a сброшен — игрок зарегистрируется заново."),
                                            true);
                                    return 1;
                                })))
                .then(Commands.literal("admins")
                        .executes(ctx -> {
                            ctx.getSource().sendSuccess(
                                    () -> Component.literal("§aАдмины (2FA): §e"
                                            + String.join(", ", AuthManager.get().admins())),
                                    false);
                            return 1;
                        }))
                .then(Commands.literal("role")
                        .requires(AuthCommands::isServerConsole)
                        .then(Commands.literal("admin")
                                .then(Commands.literal("grant")
                                        .then(Commands.argument("nick", StringArgumentType.word())
                                                .executes(ctx -> setAdmin(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "nick"), true))))
                                .then(Commands.literal("revoke")
                                        .then(Commands.argument("nick", StringArgumentType.word())
                                                .executes(ctx -> setAdmin(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "nick"), false))))))
                .then(Commands.literal("pacify")
                        .executes(ctx -> {
                            if (ctx.getSource().getEntity() instanceof ServerPlayer sp) {
                                Pacify.toggle(sp);
                            } else {
                                boolean now = !AuthManager.get().isPacifyOn();
                                AuthManager.get().setPacifyOn(now);
                                MinezoneAuth.LOGGER.info("MinezoneAuth: мирный режим мобов {}",
                                        now ? "включён" : "выключен");
                            }
                            return 1;
                        })));
    }

    private static boolean isServerConsole(CommandSourceStack source) {
        var server = source.getServer();
        return server.isDedicatedServer() && source.getEntity() == null && source.hasPermission(4)
                && source.source == server;
    }

    private static int setAdmin(CommandSourceStack source, String name, boolean grant) {
        if (!isServerConsole(source) || !source.getServer().isSameThread()) return 0;
        try {
            AuthManager.get().setAdmin(source.getServer(), name, grant);
            source.sendSuccess(() -> Component.literal(grant ? "Роль администратора назначена."
                    : "Роль администратора отозвана."), false);
            return 1;
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.literal("Учётная запись с таким точно написанным ником не найдена."));
        } catch (IOException e) {
            MinezoneAuth.LOGGER.error("Cannot update MinezoneAuth administrator role", e);
            source.sendFailure(Component.literal("Не удалось сохранить изменение роли администратора."));
        }
        return 0;
    }

    private static int showStorage(CommandSourceStack source) {
        if (source.getEntity() instanceof ServerPlayer player
                && !MineZoneAccess.allowed(player, MineZoneAccess.UPDATES_VIEW)) {
            source.sendFailure(Component.literal("Недостаточно прав для просмотра состояния хранилища."));
            return 0;
        }
        for (String line : AuthManager.get().storageStatus())
            source.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }

    private static int showMods(CommandSourceStack source, String nick) {
        if (source.getEntity() instanceof ServerPlayer player
                && !MineZoneAccess.allowed(player, MineZoneAccess.UPDATES_VIEW)) {
            source.sendFailure(Component.literal("Недостаточно прав для просмотра расхождений модов."));
            return 0;
        }
        var lines = SyncTracker.list(nick, System.currentTimeMillis());
        if (lines.isEmpty()) source.sendSuccess(() -> Component.literal("Нет сообщений о расхождениях модов."), false);
        for (String line : lines) source.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }
}
