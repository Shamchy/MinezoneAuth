package com.minezone.auth.early;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

public final class Pack {
    public static final int MAGIC = 0x4d5a5501;
    public static final String INDEX = "0".repeat(64);
    static final String OPTIONAL_INDEX = "d".repeat(64);
    static final String DETAILS = "e".repeat(64);
    static final String FAILURE = "f".repeat(64);
    public static final int MAX_INDEX = 262144;
    public record Entry(String name, long size, String hash) {
        public Entry {
            if (!safe(name) || size <= 0 || size > 536870912 || !hash.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid update entry");
        }
    }

    public record Backup(String name, long size, String hash) {
        public Backup {
            if (!safeBackupName(name) || size <= 0 || !hash.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid backup entry");
        }
    }

    static boolean safeBackupName(String name) {
        if (!name.toLowerCase(Locale.ROOT).endsWith(".jar") ||
                name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0 ||
                name.chars().anyMatch(Character::isISOControl) ||
                name.matches("(?i)(con|aux|prn|nul|com\\d|lpt\\d)\\..*")) return false;
        try {
            Path file = Path.of(name);
            return file.getRoot() == null && file.getNameCount() == 1 && file.toString().equals(name);
        } catch (InvalidPathException invalid) {
            return false;
        }
    }

    public static boolean safe(String name) {
        return name.matches("[a-zA-Z0-9_+\\[][a-zA-Z0-9_+ .()\\[\\]-]{0,170}\\.jar")
            && !name.contains("..") && !name.matches("(?i)(con|aux|prn|nul|com\\d|lpt\\d)\\..*");
    }

    public static String hash(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            return hashStream(in);
        }
    }

    static String hashStream(InputStream in) throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            new DigestInputStream(in, digest).transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    public static byte[] encode(List<Entry> files) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(files.size());
        for (var file : files) {
            out.writeUTF(file.name());
            out.writeLong(file.size());
            out.writeUTF(file.hash());
        }
        byte[] result = bytes.toByteArray();
        decode(result);
        return result;
    }

    public static List<Entry> decode(byte[] data) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(data));
        int count = in.readInt();
        if (count < 0 || count > 512 || data.length > MAX_INDEX) throw new IOException("Invalid index");
        var names = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        List<Entry> entries = new ArrayList<>();
        long total = 0;
        for (int i = 0; i < count; i++) {
            var entry = new Entry(in.readUTF(), in.readLong(), in.readUTF());
            if (!names.add(entry.name()) || (total += entry.size()) > 4294967296L)
                throw new IOException("Duplicate or oversized update");
            entries.add(entry);
        }
        if (in.read() != -1) throw new IOException("Trailing bytes");
        return List.copyOf(entries);
    }

    // The local move plan uses actual filenames from the filesystem. Network entries stay strict.
    static byte[] encodeBackups(List<Backup> backups) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(backups.size());
        for (var backup : backups) {
            out.writeUTF(backup.name());
            out.writeLong(backup.size());
            out.writeUTF(backup.hash());
        }
        byte[] result = bytes.toByteArray();
        decodeBackups(result);
        return result;
    }

    public static List<Backup> decodeBackups(byte[] data) throws IOException {
        var in = new DataInputStream(new ByteArrayInputStream(data));
        int count = in.readInt();
        if (count < 0) throw new IOException("Invalid backup plan");
        var names = new HashSet<String>();
        var backups = new ArrayList<Backup>();
        for (int i = 0; i < count; i++) {
            var backup = new Backup(in.readUTF(), in.readLong(), in.readUTF());
            if (!names.add(backup.name())) throw new IOException("Duplicate backup: " + backup.name());
            backups.add(backup);
        }
        if (in.read() != -1) throw new IOException("Trailing bytes");
        return List.copyOf(backups);
    }
}
