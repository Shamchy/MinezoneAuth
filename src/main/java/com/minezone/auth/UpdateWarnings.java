package com.minezone.auth;

import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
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
        private boolean legacy;

        Schedule(boolean hasInfoChannel) {
            // Clients predating file descriptions can't send InfoRequest.
            legacy = !hasInfoChannel;
        }

        void onInfoRequest() {
            legacy = true;
        }

        Notice poll(boolean authorized) {
            if (!legacy || !authorized) return Notice.NONE;
            return switch (++seconds) {
                case 3 -> Notice.TITLE;
                case 10 -> Notice.CHAT;
                case 63, 183 -> Notice.REMINDER;
                default -> Notice.NONE;
            };
        }

        boolean finished() { return seconds >= 183; }
    }

    static void watch(ServerPlayer player, boolean hasInfoChannel) {
        pending.put(player.connection.getConnection(), new Schedule(hasInfoChannel));
    }

    static void onInfoRequest(ServerPlayer player) {
        // Never re-arm after a file request, logout or the last reminder.
        var schedule = pending.get(player.connection.getConnection());
        if (schedule != null) schedule.onInfoRequest();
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
                    Component.literal("§eВ версии 1.3.4 нажми §f§lU")));
            player.connection.send(new ClientboundSetTitleTextPacket(
                    Component.literal("§c§lПроверь моды")));
        } else if (notice == Notice.CHAT) {
            player.sendSystemMessage(Component.literal(
                    "§c§l[MineZone] Важно! §r§fСервер не получил подтверждение актуальности сборки.\n"
                    + "§eНа старой версии могут не работать список игроков и другие функции. Возможны ошибки при входе.\n"
                    + "§fВ MinezoneAuth 1.3.4 нажми §e§lU§r§f → §a«Скачать»§f → дождись конца загрузки → нажми §a«Закрыть»§f.\n"
                    + "§c§lНе нажимай «Позже»! §r§cЕсли выбрать «Позже» после скачивания, клиент не обновится.\n"
                    + "§fПосле закрытия игры запусти её снова. "
                    + "Если клавишу меняли, проверь настройки управления Minezone."));
        } else {
            player.displayClientMessage(Component.literal(
                    "§e1.3.4 • U → Скачать → Закрыть. §cНе нажимай «Позже»!"), true);
        }
    }
}
