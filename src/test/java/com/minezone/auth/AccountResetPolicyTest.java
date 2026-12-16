package com.minezone.auth;

import org.junit.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public final class AccountResetPolicyTest {
    @Test public void blocksKnownArchitectEvenFromConsole() {
        UUID architect = UUID.randomUUID();
        assertNotNull(AuthManager.architectResetRestriction(Set.of(architect), architect, false));
        assertNotNull(AuthManager.architectResetRestriction(Set.of(architect), architect, true));
    }

    @Test public void unresolvedIdentityRequiresConsoleWhenArchitectsExist() {
        Set<UUID> architects = Set.of(UUID.randomUUID());
        assertNotNull(AuthManager.architectResetRestriction(architects, null, false));
        assertNull(AuthManager.architectResetRestriction(architects, null, true));
    }

    @Test public void leavesKnownNonArchitectAndEmptyRoleListUnrestricted() {
        assertNull(AuthManager.architectResetRestriction(Set.of(UUID.randomUUID()), UUID.randomUUID(), false));
        assertNull(AuthManager.architectResetRestriction(Set.of(), null, false));
    }
}
