package com.minezone.auth.client;

import com.minezone.auth.early.ModInventory;
import com.minezone.auth.early.Pack;
import com.minezone.auth.early.UpdatePeer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** The helper must see the same files and backups that the player approved. */
record StagedUpdate(Path path, List<Pack.Entry> files, List<Pack.Entry> keep,
                    List<Pack.Backup> removals, List<Pack.Backup> backups) {
    static StagedUpdate read(Path path, List<Pack.Entry> files, List<Pack.Entry> manifest,
                             List<Pack.Backup> removals) throws IOException {
        var keep = manifest.stream().filter(entry -> !files.contains(entry)).toList();
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)
                || !Pack.decode(data(path, "index")).equals(files)
                || !Pack.decode(data(path, "keep")).equals(keep)
                || !(removals.isEmpty() ? Files.notExists(path.resolve("remove"), NOFOLLOW_LINKS)
                    : BackupPlan.same(removals, Pack.decodeBackups(data(path, "remove")))))
            throw new IOException("Staged update does not match the offer");
        var move = Pack.decodeBackups(data(path, "move"));
        if (!move.containsAll(removals)) throw new IOException("Missing planned backup");
        return new StagedUpdate(path, files, keep, removals, move);
    }

    private static byte[] data(Path path, String name) throws IOException {
        Path file = path.resolve(name);
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 4 * 1024 * 1024)
            throw new IOException("Invalid staged plan");
        return Files.readAllBytes(file);
    }

    boolean needsConsent(List<Pack.Backup> expected) {
        return !BackupPlan.same(expected, backups);
    }

    boolean unchanged(Path mods, List<Pack.Entry> manifest, List<Pack.Entry> downloads,
                      List<Pack.Backup> currentRemovals) throws IOException {
        if (!BackupPlan.same(removals, currentRemovals)
                || !equals(read(path, downloads, manifest, currentRemovals))) return false;
        for (var file : files) if (!UpdatePeer.current(path, file)) return false;
        for (var file : keep) if (!UpdatePeer.current(mods, file)) return false;
        var current = new ArrayList<>(ModInventory.backups(mods, manifest, downloads, path));
        current.addAll(currentRemovals);
        return BackupPlan.same(backups, current);
    }

    // Only a rejected, never launched stage belongs to the client. Leave changed workspaces alone.
    void discard() {
        try {
            var manifest = new ArrayList<>(keep);
            manifest.addAll(files);
            if (!equals(read(path, files, manifest, removals))) return;
            var names = new ArrayList<>(List.of("move", "index", "keep"));
            if (!removals.isEmpty()) names.add("remove");
            for (var file : files) {
                if (!UpdatePeer.current(path, file)) return;
                names.add(file.name());
            }
            try (var contents = Files.list(path)) {
                if (contents.count() != names.size()) return;
            }
            for (String name : names) Files.delete(path.resolve(name));
            Files.delete(path);
        } catch (IOException error) {
            System.getLogger(StagedUpdate.class.getName()).log(System.Logger.Level.WARNING,
                    "Could not discard the cancelled update", error);
        }
    }
}
