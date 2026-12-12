package com.minezone.auth;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.CommandEvent;

import java.util.Locale;

/**
 * Приватность владельца: тихие /tp (в т.ч. телепорт из JourneyMap) и /gamemode —
 * без сообщений в чат и без записи в консоль.
 * Владелец задаётся в config/minezoneauth/owner.txt.
 * Ванильный logAdminCommands отключён в AuthEvents; команды остальных админов
 * пишем в лог здесь, чтобы аудит сохранился.
 */
@EventBusSubscriber(modid = MinezoneAuth.MODID, bus = EventBusSubscriber.Bus.GAME)
public final class OwnerPrivacy {
    private OwnerPrivacy() {
    }

    @SubscribeEvent
    public static void onCommand(CommandEvent e) {
        CommandSourceStack src = e.getParseResults().getContext().getSource();
        if (!(src.getEntity() instanceof ServerPlayer sp)) {
            return; // консоль/командный блок — не трогаем
        }
        String name = sp.getGameProfile().getName();
        String cmd = e.getParseResults().getReader().getString().trim();
        String lower = cmd.toLowerCase(Locale.ROOT);

        // Замена ванильного журнала: пишем команды остальных админов (владелец — нет)
        if (!AuthManager.get().isOwner(name)
                && sp.hasPermissions(2)
                && !AuthManager.get().isPending(sp.getUUID())) {
            MinezoneAuth.LOGGER.info("{} issued server command: {}", name, cmd);
        }

        if (!AuthManager.get().isOwner(name)) {
            return;
        }

        if (lower.startsWith("tp ") || lower.equals("tp")
                || lower.startsWith("teleport ") || lower.equals("teleport")) {
            if (handleTp(sp, cmd)) {
                e.setCanceled(true);
            }
        } else if (lower.startsWith("gamemode ") || lower.equals("gamemode")) {
            if (handleGamemode(sp, cmd)) {
                e.setCanceled(true);
            }
        }
    }

    private static boolean handleTp(ServerPlayer sp, String cmd) {
        String[] parts = cmd.trim().split("\\s+");
        try {
            if (parts.length >= 4) {
                // /tp <x> <y> <z> [yaw pitch] — так телепортирует JourneyMap
                double x = Double.parseDouble(parts[1]);
                double y = Double.parseDouble(parts[2]);
                double z = Double.parseDouble(parts[3]);
                if (parts.length >= 6) {
                    float yaw = Float.parseFloat(parts[4]);
                    float pitch = Float.parseFloat(parts[5]);
                    sp.teleportTo(sp.serverLevel(), x, y, z, yaw, pitch);
                } else {
                    sp.teleportTo(x, y, z);
                }
                sp.sendSystemMessage(Component.literal("§8→ §7Телепорт: §f" + fmt(x) + " " + fmt(y) + " " + fmt(z)));
                return true;
            }
            if (parts.length == 2) {
                // /tp <игрок>
                ServerPlayer target = sp.getServer().getPlayerList().getPlayerByName(parts[1]);
                if (target != null) {
                    sp.teleportTo(target.serverLevel(), target.getX(), target.getY(), target.getZ(),
                            target.getYRot(), target.getXRot());
                    sp.sendSystemMessage(Component.literal("§8→ §7Телепорт к игроку: §f"
                            + target.getGameProfile().getName()));
                    return true;
                }
            }
            if (parts.length == 3) {
                // /tp <from> <to> — только если from — сам владелец
                if (sp.getGameProfile().getName().equalsIgnoreCase(parts[1])) {
                    ServerPlayer target = sp.getServer().getPlayerList().getPlayerByName(parts[2]);
                    if (target != null) {
                        sp.teleportTo(target.serverLevel(), target.getX(), target.getY(), target.getZ(),
                                target.getYRot(), target.getXRot());
                        sp.sendSystemMessage(Component.literal("§8→ §7Телепорт к игроку: §f"
                                + target.getGameProfile().getName()));
                        return true;
                    }
                }
            }
        } catch (NumberFormatException ignored) {
        }
        sp.sendSystemMessage(Component.literal("§cТелепорт не выполнен: аргументы не распознаны."));
        return true; // команду гасим в любом случае, чтобы не светить в логе
    }

    private static boolean handleGamemode(ServerPlayer sp, String cmd) {
        String[] parts = cmd.trim().split("\\s+");
        if (parts.length == 2) {
            GameType type = parseGameType(parts[1]);
            if (type != null) {
                sp.setGameMode(type);
                sp.sendSystemMessage(Component.literal("§8→ §7Режим изменён: §f" + type.getName()));
                return true;
            }
        } else if (parts.length == 3) {
            // /gamemode <mode> <player> — только если цель — сам владелец
            if (sp.getGameProfile().getName().equalsIgnoreCase(parts[2])) {
                GameType type = parseGameType(parts[1]);
                if (type != null) {
                    sp.setGameMode(type);
                    sp.sendSystemMessage(Component.literal("§8→ §7Режим изменён: §f" + type.getName()));
                    return true;
                }
            }
        }
        sp.sendSystemMessage(Component.literal("§cРежим не изменён: аргументы не распознаны."));
        return true;
    }

    private static GameType parseGameType(String s) {
        String lower = s.toLowerCase(Locale.ROOT);
        switch (lower) {
            case "c", "creative", "1" -> {
                return GameType.CREATIVE;
            }
            case "s", "survival", "0" -> {
                return GameType.SURVIVAL;
            }
            case "a", "adventure", "2" -> {
                return GameType.ADVENTURE;
            }
            case "sp", "spectator", "3" -> {
                return GameType.SPECTATOR;
            }
            default -> {
                return null;
            }
        }
    }

    private static String fmt(double d) {
        return String.format(Locale.ROOT, "%.1f", d);
    }
}

