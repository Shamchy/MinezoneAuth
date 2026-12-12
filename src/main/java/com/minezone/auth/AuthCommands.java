package com.minezone.auth;

import com.mojang.brigadier.arguments.StringArgumentType;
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
        e.getDispatcher().register(Commands.literal("mzauth")
                .requires(src -> src.hasPermission(2))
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
}
