package com.minezone.auth;

import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.ChatFormatting;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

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
        private final boolean inline;
        private boolean offered;
        private boolean requestedInfo;

        String code() { return code; }

        boolean confirm(String input) {
            if (!repeat || !prompted || offered || !code.equals(input)) return false;
            offered = true;
            return true;
        }

        boolean acknowledgeInfoRequest() {
            if (!offered || !inline) return false;
            requestedInfo = true;
            return true;
        }

        boolean canRequestFile() { return offered && (!inline || requestedInfo); }

        Schedule(boolean repeat, boolean inline) {
            this.repeat = repeat;
            this.inline = repeat && inline;
        }

        Notice poll(boolean authorized) {
            if (!authorized || offered || finished()) return Notice.NONE;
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
        // Never open the 1.3.x screen uninvited: it only offers Download or Quit.
        // On clients with both channels, show the warning in the screen as well.
        boolean inline = repeat && NetworkRegistry.hasChannel(player.connection, AuthPayloads.InfoList.TYPE.id())
                && NetworkRegistry.hasChannel(player.connection, AuthPayloads.InfoRequest.TYPE.id());
        pending.put(player.connection.getConnection(), new Schedule(repeat, inline));
    }

    private static Schedule eligible(ServerPlayer player) {
        if (AuthManager.get().isPending(player.getUUID()) || MigrationGate.isLimbo(player.getUUID())
                || !ServerUpdates.offersCurrentAuth()) return null;
        return pending.get(player.connection.getConnection());
    }

    // The old region handlers link JourneyMap classes unconditionally, even without the map.
    // Keep this tied to the upgrade connection, including after the player accepts the offer.
    static boolean awaitingUpgrade(ServerPlayer player) {
        return awaitingUpgrade(pending.get(player.connection.getConnection()));
    }

    static boolean awaitingUpgrade(Schedule schedule) {
        return schedule != null && schedule.repeat;
    }

    static String instructions(boolean inline) {
        return inline ? "Выбери «Скачать и перезапустить». После перезапуска зайди снова."
                : "Если окна нет, нажми U. Сначала скачай обновление, затем закрой игру. «Позже» отменит установку.";
    }

    static boolean acknowledgeInfoRequest(ServerPlayer player) {
        var schedule = eligible(player);
        return schedule != null && schedule.acknowledgeInfoRequest();
    }

    static boolean canRequestFile(ServerPlayer player) {
        var schedule = eligible(player);
        return schedule != null && schedule.canRequestFile();
    }

    static int confirm(ServerPlayer player, String code) {
        var schedule = eligible(player);
        if (schedule == null || !schedule.confirm(code)) {
            player.sendSystemMessage(Component.literal("§eПодтверждение недоступно. Используй сообщение этого сеанса."));
            return 0;
        }
        player.sendSystemMessage(Component.literal(
                "§a" + instructions(schedule.inline)));
        ServerUpdates.offerUpgrade(player, schedule.inline);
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
                    Component.literal("§eОткрой чат для обновления")));
            player.connection.send(new ClientboundSetTitleTextPacket(
                    Component.literal("§6§lОбновление MineZone")));
        } else if (notice == Notice.CHAT) {
            if (!schedule.repeat) {
                player.sendSystemMessage(Component.literal(
                        "§e[MineZone] Версия сборки не подтверждена. Если у тебя старый клиент, зайди позже."));
                return;
            }
            player.sendSystemMessage(Component.literal(
                    "§6§l[MineZone] §fОбновление для Windows • Выбор карты после обновления.\n"
                    + "§cБез резервной копии удалятся JAR Xaero World Map, Minimap и Lib, старые minezoneauth-*.jar и mods/.updates.\n"
                    + "§f" + instructions(schedule.inline) + "\n")
                    .append(Component.literal("[Открыть обновление MineZone]")
                            .withStyle(style -> style.withColor(ChatFormatting.GREEN).withUnderlined(true)
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND,
                                            "/mzupdate windows " + schedule.code())))));
        } else {
            player.displayClientMessage(Component.literal(
                    "§eСтарый обновлятор • Инструкция в чате"), true);
        }
    }
}
