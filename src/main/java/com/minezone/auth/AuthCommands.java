package com.minezone.auth;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.minezone.auth.early.SyncTracker;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@EventBusSubscriber(modid = MinezoneAuth.MODID, bus = EventBusSubscriber.Bus.GAME)
public final class AuthCommands {
    private AuthCommands() {
    }

    @SubscribeEvent
    public static void register(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("mzupdate")
                .then(Commands.literal("windows-no-xaero")
                        .then(Commands.argument("confirmation", StringArgumentType.word())
                                .executes(ctx -> UpdateWarnings.confirm(ctx.getSource().getPlayerOrException(),
                                        StringArgumentType.getString(ctx, "confirmation"))))));
        e.getDispatcher().register(Commands.literal("mzauth")
                .requires(src -> src.hasPermission(2))
                .then(Commands.literal("mods")
                        .executes(ctx -> showMods(ctx.getSource(), null))
                        .then(Commands.argument("nick", StringArgumentType.word())
                                .executes(ctx -> showMods(ctx.getSource(), StringArgumentType.getString(ctx, "nick")))))
                .then(Commands.literal("reset")
                        .then(Commands.argument("nick", StringArgumentType.word())
                                .executes(ctx -> {
                                    String nick = StringArgumentType.getString(ctx, "nick");
                                    AuthManager.get().resetAccount(nick);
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

    private static int showMods(CommandSourceStack source, String nick) {
        var lines = SyncTracker.list(nick, System.currentTimeMillis());
        if (lines.isEmpty()) source.sendSuccess(() -> Component.literal("Нет сообщений о расхождениях модов."), false);
        for (String line : lines) source.sendSuccess(() -> Component.literal(line), false);
        return 1;
    }
}
