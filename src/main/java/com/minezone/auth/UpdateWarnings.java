package com.minezone.auth;

import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.ChatFormatting;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;

/** Server-side reminders for clients using the old in-game updater. Server thread only. */
final class UpdateWarnings {
    private static final Map<Connection, Schedule> pending = new HashMap<>();

    private UpdateWarnings() {}

    enum Notice { NONE, TITLE, CHAT, REMINDER }

    static final class Schedule {
        private int seconds;
        private final boolean repeat;
        private final String code = java.util.UUID.randomUUID().toString();
        private boolean prompted;
        private boolean confirmed;

        String code() { return code; }

        boolean confirm(String input) {
            if (!repeat || !prompted || confirmed || !code.equals(input)) return false;
            confirmed = true;
            return true;
        }

        boolean confirmed() { return confirmed; }

        Schedule(boolean repeat) { this.repeat = repeat; }

        Notice poll(boolean authorized) {
            if (!authorized || confirmed || finished()) return Notice.NONE;
            seconds++;
            // Without a current Auth download even an up-to-date client may have no report.
            if (!repeat) return seconds == 10 ? Notice.CHAT : Notice.NONE;
            if (seconds == 3) return Notice.TITLE;
            if (seconds == 63 || (seconds >= 183 && (seconds - 183) % 180 == 0)) return Notice.REMINDER;
            if (seconds == 10 || seconds == 70 || (seconds >= 190 && (seconds - 190) % 180 == 0)) {
                prompted = true;
                return Notice.CHAT;
            }
            return Notice.NONE;
        }

        boolean finished() { return !repeat && seconds >= 10; }
    }

    static void watch(ServerPlayer player, boolean repeat) {
        pending.put(player.connection.getConnection(), new Schedule(repeat));
    }

    private static Schedule eligible(ServerPlayer player) {
        if (AuthManager.get().isPending(player.getUUID()) || MigrationGate.isLimbo(player.getUUID())
                || !ServerUpdates.offersCurrentAuth()) return null;
        return pending.get(player.connection.getConnection());
    }

    static boolean confirmed(ServerPlayer player) {
        var schedule = eligible(player);
        return schedule != null && schedule.confirmed();
    }

    static int confirm(ServerPlayer player, String code) {
        var schedule = eligible(player);
        if (schedule == null || !schedule.confirm(code)) {
            player.sendSystemMessage(Component.literal("§eПодтверждение недоступно. Используй сообщение этого сеанса."));
            return 0;
        }
        player.sendSystemMessage(Component.literal(
                "§aНажми «Скачать». Если окно не открылось, нажми U. После загрузки закрой игру и зайди снова."));
        ServerUpdates.offerUpgrade(player);
        return 1;
    }

    static void stop(ServerPlayer player) {
        pending.remove(player.connection.getConnection());
    }

    static void clear() { pending.clear(); }

    static void tick(ServerPlayer player, boolean authorized) {
        var schedule = pending.get(player.connection.getConnection());
        if (schedule == null) return;
        Notice notice = schedule.poll(authorized);
        if (schedule.finished()) stop(player);
        if (notice == Notice.NONE) return;
        if (notice == Notice.TITLE) {
            // Six seconds on screen leave one second before the chat message.
            player.connection.send(new ClientboundSetTitlesAnimationPacket(10, 90, 20));
            player.connection.send(new ClientboundSetSubtitleTextPacket(
                    Component.literal("§eСтарый клиент? Открой чат")));
            player.connection.send(new ClientboundSetTitleTextPacket(
                    Component.literal("§6§lОбновление MineZone")));
        } else if (notice == Notice.CHAT) {
            if (!schedule.repeat) {
                player.sendSystemMessage(Component.literal(
                        "§e[MineZone] Версия сборки не подтверждена. Если у тебя старый клиент, зайди позже."));
                return;
            }
            player.sendSystemMessage(Component.literal(
                    "§6§l[MineZone] §fMinezoneAuth 1.3.6 и ниже на Windows? Обновись перед игрой.\n"
                    + "§cBAT без копии удаляет JAR Xaero World Map, Minimap и Lib, старые minezoneauth-*.jar и mods/.updates. "
                    + "Если есть Xaero, своя сборка или сомнения, не подтверждай.\n"
                    + "§fНажми на строку ниже и Enter. Затем выбери «Скачать». Если окна нет, нажми U.\n")
                    .append(Component.literal("[У меня Windows и нет модов Xaero. Обновить]")
                            .withStyle(style -> style.withColor(ChatFormatting.GREEN).withUnderlined(true)
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND,
                                            "/mzupdate windows-no-xaero " + schedule.code())))));
        } else {
            player.displayClientMessage(Component.literal(
                    "§eMinezoneAuth 1.3.6 и ниже • Инструкция в чате"), true);
        }
    }
}
