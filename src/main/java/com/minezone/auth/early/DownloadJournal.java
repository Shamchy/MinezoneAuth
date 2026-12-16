package com.minezone.auth.early;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** Temporary ownership record for a download, never a receipt for an installation. */
final class DownloadJournal implements Closeable {
    static final String NAME = "download.pending";
    static final int BLOCK = 65536;
    private static final int MAGIC = 0x4d5a4401;
    private static final int HASH = 32;
    // On some systems closing a second descriptor can drop a lock held by this JVM.
    private static final Set<Path> ACTIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Path directory;
    private final FileChannel channel;
    private final DataOutputStream out;

    private DownloadJournal(Path directory, FileChannel channel) {
        this.directory = directory;
        this.channel = channel;
        this.out = new DataOutputStream(Channels.newOutputStream(channel));
    }

    static DownloadJournal start(Path stage, List<Pack.Entry> files) throws IOException {
        byte[] plan = Pack.encode(files);
        Path directory = stage.toAbsolutePath().normalize();
        if (!ACTIVE.add(directory)) throw new IOException("Download already active");
        try {
            var channel = FileChannel.open(directory.resolve(NAME), CREATE_NEW, WRITE, NOFOLLOW_LINKS);
            try {
                channel.lock(); // Released by close or process death, including a forced exit.
                var journal = new DownloadJournal(directory, channel);
                journal.out.writeInt(MAGIC);
                journal.out.writeUTF(directory.getFileName().toString());
                journal.out.writeInt(plan.length);
                journal.out.write(plan);
                journal.out.write(sha256().digest(plan));
                channel.force(true);
                return journal;
            } catch (IOException | RuntimeException e) {
                channel.close();
                throw e;
            }
        } catch (IOException | RuntimeException e) {
            ACTIVE.remove(directory);
            throw e;
        }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    // Write the proof first. A crash can leave a proof without its block, never a trusted
    // arbitrary prefix. No server address, credentials or restart arguments are persisted.
    void record(byte[] bytes, int length) throws IOException {
        var digest = sha256();
        digest.update(bytes, 0, length);
        out.write(digest.digest());
    }

    @Override public void close() throws IOException {
        try { channel.close(); }
        finally { ACTIVE.remove(directory); }
    }

    static void recover(Path stage) throws IOException {
        if (ACTIVE.contains(stage.toAbsolutePath().normalize())) return;
        Path marker = stage.resolve(NAME);
        if (!stage.getFileName().toString().matches("\\.minezone-stage-[0-9]+")
                || !BackupRetention.plainDirectory(stage) || !regular(marker)) return;
        var original = Files.readAttributes(marker, BasicFileAttributes.class, NOFOLLOW_LINKS);
        try (var channel = FileChannel.open(marker, READ, WRITE, NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null) return;
            var in = new DataInputStream(Channels.newInputStream(channel));
            if (in.readInt() != MAGIC || !in.readUTF().equals(stage.getFileName().toString())) return;
            int length = in.readInt();
            if (length < 4 || length > Pack.MAX_INDEX) return;
            byte[] plan = in.readNBytes(length);
            if (!MessageDigest.isEqual(sha256().digest(plan), in.readNBytes(HASH))) return;
            var entries = Pack.decode(plan);
            long header = channel.position();
            long blocks = entries.stream().mapToLong(e -> Math.ceilDiv(e.size(), BLOCK)).sum();
            if (channel.size() > header + blocks * HASH || (channel.size() - header) % HASH != 0) return;

            // Downloads are sequential. A valid workspace is a prefix of complete files,
            // optionally followed by one partial file. Any plan, backup or extra blocks it.
            int count;
            try (var files = Files.list(stage)) {
                count = (int) files.limit(entries.size() + 2L).count() - 1;
            }
            if (count < 0 || count > entries.size()) return;
            var paths = new ArrayList<Path>();
            var offsets = new ArrayList<Long>();
            for (int i = 0; i < count; i++) {
                var entry = entries.get(i);
                Path file = stage.resolve(entry.name());
                if (i == count - 1 && Files.notExists(file, NOFOLLOW_LINKS))
                    file = stage.resolve(entry.name() + ".part");
                if (!verified(file, entry, channel, header, false)) return;
                paths.add(file);
                offsets.add(header);
                header += Math.ceilDiv(entry.size(), BLOCK) * HASH;
            }
            // Reverse order preserves a valid prefix if cleanup itself is interrupted.
            for (int i = count - 1; i >= 0; i--)
                if (!verified(paths.get(i), entries.get(i), channel, offsets.get(i), true)) return;
        } catch (OverlappingFileLockException active) {
            return;
        }
        var current = Files.readAttributes(marker, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!current.isRegularFile() || current.size() != original.size()
                || !current.lastModifiedTime().equals(original.lastModifiedTime())
                || !Objects.equals(current.fileKey(), original.fileKey())) return;
        Files.delete(marker);
        Files.delete(stage);
    }

    private static boolean regular(Path file) throws IOException {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return false;
        return !file.getFileSystem().supportedFileAttributeViews().contains("unix")
                || Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS));
    }

    private static boolean verified(Path file, Pack.Entry entry, FileChannel journal, long offset, boolean remove)
            throws IOException {
        if (!regular(file)) return false;
        var before = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (before.isOther() || before.size() > entry.size()) return false;
        try (var data = FileChannel.open(file, READ, NOFOLLOW_LINKS);
             var lock = data.tryLock(0, Long.MAX_VALUE, true)) {
            if (lock == null) return false;
            var input = Channels.newInputStream(data);
            if (file.getFileName().toString().equals(entry.name())) {
                if (before.size() != entry.size() || !entry.hash().equals(Pack.hashStream(input))) return false;
            } else {
                if (before.size() != entry.size() && before.size() % BLOCK != 0) return false;
                journal.position(offset);
                var proofs = Channels.newInputStream(journal);
                var digest = sha256();
                var buffer = new byte[BLOCK];
                for (long left = before.size(); left > 0; left -= BLOCK) {
                    int n = (int) Math.min(left, BLOCK);
                    if (input.readNBytes(buffer, 0, n) != n) return false;
                    digest.update(buffer, 0, n);
                    if (!MessageDigest.isEqual(digest.digest(), proofs.readNBytes(HASH))) return false;
                }
            }
            var after = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (!after.isRegularFile() || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())
                    || !Objects.equals(before.fileKey(), after.fileKey())) return false;
            if (remove) Files.delete(file);
            return true;
        }
    }
}
