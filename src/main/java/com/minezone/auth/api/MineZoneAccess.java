package com.minezone.auth.api;

import com.minezone.auth.AuthManager;
import com.minezone.auth.MigrationGate;
import com.minezone.auth.early.SyncTracker;
import com.minezone.auth.storage.RoleStore;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Stable authorization and diagnostics entry point for integrations on the server thread. */
public final class MineZoneAccess {
    public static final String SESSION_READY = "session.ready";
    public static final String PACKS_ADMIN = "packs.admin";
    public static final String PACKS_ARCHITECT = "packs.architect";
    public static final String REGIONS_MANAGE = "regions.manage";
    public static final String UPDATES_VIEW = "updates.view";

    private MineZoneAccess() {}

    /**
     * Checks the current connection and permission. An unknown key always denies access.
     * PACKS_ADMIN grants the MinezoneAuth administrator role. Pack Sync applies its configured operator
     * level independently, with SESSION_READY required for both paths.
     */
    public static boolean allowed(ServerPlayer player, String permission) {
        if (player == null || permission == null || MigrationGate.isLimbo(player.getUUID())) return false;
        var auth = AuthManager.get();
        if (!auth.hasSession(player)) return false;
        return switch (permission) {
            case SESSION_READY -> true;
            case PACKS_ADMIN -> auth.isAdmin(player.getGameProfile().getName());
            case PACKS_ARCHITECT -> auth.packArchitects().contains(player.getUUID());
            case REGIONS_MANAGE -> regionRole(player, player.hasPermissions(2));
            case UPDATES_VIEW -> player.hasPermissions(2);
            default -> false;
        };
    }

    /** One-time migration from the validated Pack Sync registry during ServerStartedEvent. */
    public static void importPackArchitects(Set<UUID> legacy) throws IOException {
        AuthManager.get().importPackArchitects(legacy);
    }

    public static Set<UUID> packArchitects() {
        return AuthManager.get().packArchitects();
    }

    /**
     * Process-local revision of the committed role snapshot, safe to read on worker threads.
     * Evaluate the permissions themselves on the server thread.
     */
    public static long packRoleRevision() {
        return RoleStore.revision();
    }

    public static boolean canManagePacks(CommandSourceStack source, int opLevel) {
        if (source == null || opLevel < 2 || opLevel > 4) return false;
        if (source.getEntity() instanceof ServerPlayer player) {
            return allowed(player, SESSION_READY)
                    && (player.hasPermissions(opLevel) || allowed(player, PACKS_ADMIN));
        }
        return source.hasPermission(opLevel);
    }

    public static void setPackArchitect(CommandSourceStack source, UUID target, boolean grant, int opLevel)
            throws IOException {
        AuthManager.get().setPackArchitect(source, target, grant, opLevel);
    }

    /**
     * Role predicate for Brigadier's command tree, which can be sent before login.
     * AuthEvents checks the session before a command runs.
     */
    public static boolean showRegionCommands(CommandSourceStack source) {
        return source.getEntity() instanceof ServerPlayer player
                ? regionRole(player, source.hasPermission(2))
                : source.hasPermission(2);
    }

    private static boolean regionRole(ServerPlayer player, boolean operator) {
        if (operator) return true;
        String name = player.getGameProfile().getName();
        var auth = AuthManager.get();
        return auth.isOwner(name) || auth.isAdmin(name);
    }

    /** Same live permission as the F8 report. Never exposes player or credential data. */
    public static List<String> storageStatus(ServerPlayer player) {
        return allowed(player, UPDATES_VIEW) ? AuthManager.get().storageStatus() : List.of();
    }

    /** Bounded snapshot of recent discrepancies. Reads recheck the caller's permission. */
    public static List<String> discrepancies(ServerPlayer player) {
        return allowed(player, UPDATES_VIEW) ? SyncTracker.snapshot(System.currentTimeMillis()) : List.of();
    }
}
