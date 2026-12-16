package com.minezone.auth.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Server-thread role store. A committed database is authoritative after migration. */
public final class RoleStore {
    private static final String ADMIN = "admin";
    private static final String ARCHITECT = "architect";
    private static final String OWNER = "owner";
    private static final String PACK_SYNC_IMPORT = "pack-sync-architects";
    private static final String OWNER_FILE_REQUIRED = "owner-file-required";
    private static final AtomicLong REVISION = new AtomicLong();

    private record Grant(String role, String name) {}
    private record Roles(Map<String, String> admins, Set<UUID> architects) {}

    private final Path db;
    private final String owner;
    private Roles roles;

    public RoleStore(Path dir, Set<String> accountNames) throws IOException {
        db = dir.resolve("permissions.db");
        Path ownerFile = dir.resolve("owner.txt");
        boolean ownerFileMissing = Files.notExists(ownerFile, LinkOption.NOFOLLOW_LINKS);
        owner = ownerFileMissing ? "" : names(ownerFile).stream().findFirst().orElse("");
        try (var c = Sqlite.open(db); var stmt = c.createStatement()) {
            Sqlite.check(c);
            c.setAutoCommit(false);
            int version;
            try (var rows = stmt.executeQuery("PRAGMA user_version")) {
                if (!rows.next()) throw new IOException("Missing permissions schema version");
                version = rows.getInt(1);
            }
            if (version < 0 || version > 2) throw new IOException("Unknown permissions schema version");
            if (version < 2) {
                Set<Grant> expected = legacyGrants(dir, owner);
                if (version == 0) {
                    stmt.execute("CREATE TABLE grants(role TEXT, name TEXT, PRIMARY KEY(role, name))");
                    stmt.execute("CREATE TABLE role_changes(changed INTEGER, role TEXT, name TEXT, granted INTEGER)");

                }
                if (version == 1 && !expected.equals(grants(c))) {
                    throw new IOException("permissions.db disagrees with admins.txt or owner.txt; reconcile before migration");
                }
                stmt.execute("ALTER TABLE grants ADD COLUMN admin_epoch TEXT");
                stmt.execute("DELETE FROM grants WHERE role='owner'");
                for (Grant grant : expected) {
                    if (!ADMIN.equals(grant.role())) continue;
                    if (version == 0) {
                        change(c, grant, true);
                    } else {
                        try (var update = c.prepareStatement("UPDATE grants SET admin_epoch=? WHERE role=? AND name=?")) {
                            update.setString(1, UUID.randomUUID().toString());
                            update.setString(2, grant.role());
                            update.setString(3, grant.name());
                            update.executeUpdate();
                        }
                    }
                }
                stmt.execute("CREATE TABLE role_metadata(key TEXT PRIMARY KEY)");
                stmt.execute("PRAGMA user_version=2");
            }
            if (ownerFileMissing && hasMetadata(c, OWNER_FILE_REQUIRED)) {
                throw new IOException("Missing owner.txt. To revoke the owner role, use an empty file.");
            }
            setMetadata(c, OWNER_FILE_REQUIRED, !owner.isEmpty());
            var loaded = snapshot(c);
            if (!accountNames.containsAll(loaded.admins().keySet())) {
                throw new IOException("Administrator role does not match an existing account's exact name");
            }
            publish(c, loaded);
        } catch (SQLException e) {
            throw new IOException("Cannot open permissions.db", e);
        }
    }

    /** Can be read without accessing any server-thread role state. */
    public static long revision() {
        return REVISION.get();
    }

    public Set<String> admins() {
        return roles.admins().keySet();
    }

    public String adminEpoch(String name) {
        return roles.admins().get(name);
    }

    public Set<UUID> architects() {
        return roles.architects();
    }

    public String owner() {
        return owner;
    }

    public void setAdmin(String name, boolean granted) throws IOException {
        update(new Grant(ADMIN, name), granted);
    }

    public void setArchitect(UUID player, boolean granted) throws IOException {
        update(new Grant(ARCHITECT, player.toString()), granted);
    }

    public void importPackArchitects(Set<UUID> legacy) throws IOException {
        try (var c = Sqlite.open(db)) {
            c.setAutoCommit(false);
            if (hasMetadata(c, PACK_SYNC_IMPORT)) return;
            for (UUID player : Set.copyOf(legacy)) change(c, new Grant(ARCHITECT, player.toString()), true);
            setMetadata(c, PACK_SYNC_IMPORT, true);
            publish(c, snapshot(c));
        } catch (SQLException e) {
            throw new IOException("Cannot migrate Pack Sync architect roles", e);
        }
    }

    private void update(Grant grant, boolean granted) throws IOException {
        try (var c = Sqlite.open(db)) {
            c.setAutoCommit(false);
            if (ARCHITECT.equals(grant.role()) && !hasMetadata(c, PACK_SYNC_IMPORT)) {
                throw new IOException("Pack Sync architect migration has not run");
            }
            change(c, grant, granted);
            publish(c, snapshot(c));
        } catch (SQLException e) {
            throw new IOException("Cannot update permissions.db", e);
        }
    }

    private void publish(Connection c, Roles updated) throws SQLException {
        c.commit();
        roles = updated;
        REVISION.incrementAndGet();
    }

    private static boolean hasMetadata(Connection c, String key) throws SQLException {
        try (var stmt = c.prepareStatement("SELECT 1 FROM role_metadata WHERE key=?")) {
            stmt.setString(1, key);
            try (var rows = stmt.executeQuery()) {
                return rows.next();
            }
        }
    }

    private static void setMetadata(Connection c, String key, boolean present) throws SQLException {
        String sql = present ? "INSERT INTO role_metadata(key) VALUES(?) ON CONFLICT(key) DO NOTHING"
                : "DELETE FROM role_metadata WHERE key=?";
        try (var stmt = c.prepareStatement(sql)) {
            stmt.setString(1, key);
            stmt.executeUpdate();
        }
    }

    private static void change(Connection c, Grant grant, boolean granted) throws SQLException {
        String sql = granted ? "INSERT INTO grants(role, name, admin_epoch) VALUES(?, ?, ?) ON CONFLICT(role, name) DO NOTHING"
                : "DELETE FROM grants WHERE role=? AND name=?";
        try (var stmt = c.prepareStatement(sql)) {
            stmt.setString(1, grant.role());
            stmt.setString(2, grant.name());
            if (granted) stmt.setString(3, ADMIN.equals(grant.role()) ? UUID.randomUUID().toString() : null);
            if (stmt.executeUpdate() == 0) return;
        }
        try (var stmt = c.prepareStatement("INSERT INTO role_changes VALUES(?, ?, ?, ?)")) {
            stmt.setLong(1, System.currentTimeMillis());
            stmt.setString(2, grant.role());
            stmt.setString(3, grant.name());
            stmt.setBoolean(4, granted);
            stmt.executeUpdate();
        }
    }

    private static Roles snapshot(Connection c) throws IOException, SQLException {
        var admins = new LinkedHashMap<String, String>();
        var architects = new LinkedHashSet<UUID>();
        try (var stmt = c.createStatement(); var rows = stmt.executeQuery("SELECT role, name, admin_epoch FROM grants")) {
            while (rows.next()) {
                String name = rows.getString(2);
                if (name == null || name.isBlank()) throw new IOException("Invalid empty role subject");
                switch (rows.getString(1)) {
                    case ADMIN -> admins.put(name, checkedUuid(rows.getString(3)).toString());
                    case ARCHITECT -> architects.add(checkedUuid(name));
                    case null, default -> throw new IOException("Unknown role in permissions.db");
                }
            }
        }
        return new Roles(Map.copyOf(admins), Set.copyOf(architects));
    }

    private static UUID checkedUuid(String value) throws IOException {
        try {
            if (value != null) {
                UUID id = UUID.fromString(value);
                if (id.toString().equals(value)) return id;
            }
        } catch (IllegalArgumentException ignored) {
        }
        throw new IOException("Invalid UUID in permissions.db");
    }

    private static Set<Grant> grants(Connection c) throws SQLException {
        var result = new LinkedHashSet<Grant>();
        try (var stmt = c.createStatement(); var rows = stmt.executeQuery("SELECT role, name FROM grants")) {
            while (rows.next()) result.add(new Grant(rows.getString(1), rows.getString(2)));
        }
        return result;
    }

    private static Set<Grant> legacyGrants(Path dir, String owner) throws IOException {
        var grants = new LinkedHashSet<Grant>();
        Path adminsFile = dir.resolve("admins.txt");
        if (!Files.notExists(adminsFile, LinkOption.NOFOLLOW_LINKS)) {
            for (String admin : names(adminsFile)) grants.add(new Grant(ADMIN, admin));
        }
        if (!owner.isEmpty()) grants.add(new Grant(OWNER, owner));
        return grants;
    }

    private static Set<String> names(Path source) throws IOException {
        Set<String> names = new LinkedHashSet<>();
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid " + source.getFileName());
        for (String line : Files.readAllLines(source)) {
            String name = line.trim().replace("\uFEFF", "");
            if (!name.isEmpty() && !name.startsWith("#")) names.add(name);
        }
        return names;
    }
}
