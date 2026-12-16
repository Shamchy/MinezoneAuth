package com.minezone.auth.storage;

import com.minezone.auth.storage.AccountStore.Account;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

public class RoleStoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void migrationPreservesExactNamesAndLegacyAdminEditsCannotRestoreAccess() throws Exception {
        Path dir = temp.newFolder().toPath();
        Files.writeString(dir.resolve("admins.txt"), "\ufeffFirst\n# comment\nFirst\nsecond\n");
        Files.writeString(dir.resolve("owner.txt"), "# comment\n Boss \nOther");
        Set<String> accounts = Set.of("First", "second");
        var roles = new RoleStore(dir, accounts);

        assertEquals(Set.of("First", "second"), roles.admins());
        assertNull(roles.adminEpoch("first"));
        String firstGrant = roles.adminEpoch("First");
        roles.setAdmin("First", true);
        assertEquals(firstGrant, roles.adminEpoch("First"));

        long beforeAdminRevocation = RoleStore.revision();
        roles.setAdmin("First", false);
        assertTrue(RoleStore.revision() > beforeAdminRevocation);
        roles.setAdmin("First", false);
        var reopened = new RoleStore(dir, accounts);
        assertEquals(Set.of("second"), reopened.admins());
        assertEquals("Boss", reopened.owner());
        assertEquals(3, auditCount(dir));
    }

    @Test public void migrationRejectsUnmatchedAccountAndDisagreementWithV1WithoutChanges() throws Exception {
        Path dir = temp.newFolder().toPath();
        var source = dir.resolve("admins.txt");
        Files.writeString(source, "Admin\n");
        assertThrows(IOException.class, () -> new RoleStore(dir, Set.of("admin")));

        try (var c = Sqlite.open(dir.resolve("permissions.db")); var stmt = c.createStatement()) {
            stmt.execute("CREATE TABLE grants(role TEXT, name TEXT, PRIMARY KEY(role, name))");
            stmt.execute("CREATE TABLE role_changes(changed INTEGER, role TEXT, name TEXT, granted INTEGER)");
            stmt.execute("INSERT INTO grants VALUES('admin', 'Admin')");
            stmt.execute("PRAGMA user_version=1");
        }
        Files.writeString(source, "Different\n");
        assertThrows(IOException.class, () -> new RoleStore(dir, Set.of("Admin", "Different")));

        Files.writeString(source, "Admin\n");
        var upgraded = new RoleStore(dir, Set.of("Admin"));
        assertEquals(Set.of("Admin"), upgraded.admins());
        assertNotNull(upgraded.adminEpoch("Admin"));
        assertEquals(0, auditCount(dir));
        assertThrows(IOException.class, () -> new RoleStore(dir, Set.of("admin")));
        assertEquals(upgraded.adminEpoch("Admin"), new RoleStore(dir, Set.of("Admin")).adminEpoch("Admin"));
    }

    @Test public void ownerFileRemainsIndependentAndRemovalRequiresExplicitEmptyFile() throws Exception {
        Path dir = temp.newFolder().toPath();
        var source = dir.resolve("owner.txt");
        assertEquals("", new RoleStore(dir, Set.of()).owner());
        Files.writeString(source, "Owner\n");
        assertEquals("Owner", new RoleStore(dir, Set.of()).owner());
        Files.delete(source);
        assertThrows(IOException.class, () -> new RoleStore(dir, Set.of()));
        Files.writeString(source, "");
        assertEquals("", new RoleStore(dir, Set.of()).owner());
        Files.delete(source);
        assertEquals("", new RoleStore(dir, Set.of()).owner());
    }

    @Test public void architectImportRollsBackFirstAttemptAndReplayCannotResurrectRevocation() throws Exception {
        Path dir = temp.newFolder().toPath();
        var roles = new RoleStore(dir, Set.of());
        UUID previous = UUID.randomUUID();
        Set<UUID> legacy = Set.of(previous, UUID.randomUUID());
        assertThrows(IOException.class, () -> roles.setArchitect(previous, true));
        try (var c = Sqlite.open(dir.resolve("permissions.db")); var stmt = c.createStatement()) {
            stmt.execute("CREATE TRIGGER bad_import BEFORE INSERT ON role_metadata "
                    + "WHEN NEW.key='pack-sync-architects' BEGIN SELECT RAISE(ABORT, 'injected failure'); END");
        }
        long beforeImport = RoleStore.revision();
        assertThrows(IOException.class, () -> roles.importPackArchitects(legacy));
        assertEquals(beforeImport, RoleStore.revision());
        assertTrue(roles.architects().isEmpty());
        assertEquals(0, auditCount(dir));
        try (var c = Sqlite.open(dir.resolve("permissions.db")); var stmt = c.createStatement()) {
            stmt.execute("DROP TRIGGER bad_import");
        }

        roles.importPackArchitects(legacy);
        long afterImport = RoleStore.revision();
        assertTrue(afterImport > beforeImport);
        assertEquals(legacy, roles.architects());
        assertTrue(roles.admins().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> roles.architects().clear());
        roles.setArchitect(previous, false);
        long afterRevocation = RoleStore.revision();
        assertTrue(afterRevocation > afterImport);
        var restarted = new RoleStore(dir, Set.of());
        long afterLoad = RoleStore.revision();
        assertTrue(afterLoad > afterRevocation);
        restarted.importPackArchitects(legacy);
        assertEquals(afterLoad, RoleStore.revision());
        assertEquals(1, restarted.architects().size());
        assertFalse(restarted.architects().contains(previous));
        assertEquals(3, auditCount(dir));
    }

    @Test public void repeatGrantRequiresNewVerificationDespiteExistingTotpSecret() throws Exception {
        Path dir = temp.newFolder().toPath();
        var store = new AccountStore(dir);
        var roles = new RoleStore(dir, Set.of("Admin"));
        roles.setAdmin("Admin", true);
        String epoch = roles.adminEpoch("Admin");
        assertFalse(new Account("salt", "hash", "secret", "ip", 42).hasAdminVerification(epoch));

        store.save("Admin", new Account("salt", "hash", "secret", "ip", 42, epoch));
        var verified = store.load().get("Admin");
        assertTrue(verified.hasAdminVerification(epoch));
        roles.setAdmin("Admin", false);
        assertFalse(verified.hasAdminVerification(roles.adminEpoch("Admin")));
        roles.setAdmin("Admin", true);
        assertFalse(verified.hasAdminVerification(roles.adminEpoch("Admin")));
    }

    private static int auditCount(Path dir) throws Exception {
        try (var c = Sqlite.open(dir.resolve("permissions.db")); var stmt = c.createStatement();
             var rows = stmt.executeQuery("SELECT count(*) FROM role_changes")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }
}
