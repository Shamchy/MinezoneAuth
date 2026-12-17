package com.minezone.auth.early;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongConsumer;

public final class Installer {
    public static UpdatePeer profile(Path root, String host, int port) throws IOException {
        Path config = root.resolve("config/minezoneauth/servers.properties");
        if (!Files.exists(config)) return null;
        Properties profiles = new Properties();
        try (var in = Files.newInputStream(config)) { profiles.load(in); }
        String value = profiles.getProperty(host.toLowerCase(Locale.ROOT)+"@"+port);
        if (value == null) return null;
        String[] parts = value.trim().split("\\s+");
        if (parts.length != 2) throw new IOException("Invalid Minezone update profile");
        return new UpdatePeer(host, port, parts[0], parts[1]);
    }

    public static Path stage(Path mods, UpdatePeer peer, List<Pack.Entry> files, LongConsumer progress) throws Exception {
        return stage(mods,peer,files,files,progress);
    }

    public static Path stage(Path mods, UpdatePeer peer, List<Pack.Entry> manifest,
                             List<Pack.Entry> files, LongConsumer progress) throws Exception {
        return stage(mods,peer,manifest,files,progress,List.of());
    }

    public static Path stage(Path mods, UpdatePeer peer, List<Pack.Entry> manifest,
                             List<Pack.Entry> files, LongConsumer progress, List<Pack.Backup> removals) throws Exception {
        if (!manifest.containsAll(files)) throw new IOException("Unknown download");
        Path stage = Files.createTempDirectory(mods.getParent(),".minezone-stage-");
        try (var journal = DownloadJournal.start(stage, files)) {
            for (var entry : files) peer.download(entry,stage,progress,journal);
            var keep = manifest.stream().filter(e -> !files.contains(e)).toList();
            verify(mods,keep);
            var duplicates = ModInventory.backups(mods,manifest,files,stage);
            ModInventory.validateRemovals(mods,removals,duplicates,keep,files,stage);
            var backups = new ArrayList<>(duplicates);
            backups.addAll(removals);
            if (!removals.isEmpty()) Files.write(stage.resolve("remove"), Pack.encodeBackups(removals), StandardOpenOption.CREATE_NEW);
            Files.write(stage.resolve("keep"), Pack.encode(keep), StandardOpenOption.CREATE_NEW);
            Files.write(stage.resolve("move"), Pack.encodeBackups(backups), StandardOpenOption.CREATE_NEW);
            Files.write(stage.resolve("index"), Pack.encode(files), StandardOpenOption.CREATE_NEW);
        } catch (Exception failure) {
            // A foreign file or an install plan already on disk makes this workspace ineligible.
            try {
                DownloadJournal.recover(stage);
            } catch (IOException | RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        Files.delete(stage.resolve(DownloadJournal.NAME));
        return stage;
    }

    public static void afterExit(Path stage) throws IOException {
        // Legacy unattended callers never displayed a fixed list of backups.
        prepare(stage, "install").getOutputStream().close();
    }

    public static Process prepare(Path stage) throws IOException {
        return prepare(stage, "install-confirmed");
    }

    private static Process prepare(Path stage, String mode) throws IOException {
        for (Class<?> c : List.of(Installer.class,BackupRetention.class,DownloadJournal.class,Pack.class,Pack.Entry.class,Pack.Backup.class,UpdatePeer.class,
                UpdatePeer.IncompleteResponseException.class,
                ModInventory.class,ModInventory.Metadata.class,ModInventory.RequiredMapException.class,
                ModInventory.RequiredOptionalModException.class)) {
            String name = c.getName().replace('.','/')+".class";
            Path path = stage.resolve(name);
            Files.createDirectories(path.getParent());
            try (var in = c.getResourceAsStream("/"+name)) { Files.copy(Objects.requireNonNull(in),path); }
        }
        String java = Path.of(System.getProperty("java.home"),"bin",File.separatorChar=='\\'?"java.exe":"java").toString();
        String cp = withParser(stage.toString(), stage);
        var command = new ArrayList<String>();
        // A launcher can close its terminal as soon as the game exits. Inherit SIG_IGN
        // across exec. Only fixed shell code is evaluated, all paths stay separate argv.
        if (File.separatorChar == '/')
            command.addAll(List.of("/bin/sh", "-c", "trap '' HUP; exec \"$@\"", "minezone-install"));
        command.addAll(List.of(java, "-cp", cp, Installer.class.getName(), mode,
                Long.toString(ProcessHandle.current().pid())));
        Process helper = new ProcessBuilder(command).directory(stage.toFile()).redirectErrorStream(true)
                .redirectOutput(stage.resolve("install.log").toFile()).start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!Files.exists(stage.resolve("installer.ready"))) {
                if (helper.waitFor(25, TimeUnit.MILLISECONDS))
                    throw new IOException("Installer exited before ready: " + helper.exitValue());
                if (System.nanoTime() - deadline >= 0)
                    throw new IOException("Installer startup timed out");
            }
            return helper;
        } catch (InterruptedException interrupted) {
            helper.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Installer startup interrupted", interrupted);
        } catch (IOException failure) {
            helper.destroyForcibly();
            throw failure;
        }
    }

    private static String withParser(String cp, Path dir) throws IOException {
        for (String lib : List.of("core", "toml")) {
            Path jar = dir.resolve("minezone-" + lib + ".bin");
            try (var in = Installer.class.getResourceAsStream("/META-INF/minezone-preload/"+lib+".bin")) {
                if (in == null) throw new IOException("Missing embedded parser: "+lib);
                Files.copy(in,jar);
            }
            cp += File.pathSeparator+jar;
        }
        return cp;
    }

    // The anonymous pipe is owned by this JVM and the waiting installer only.
    public static void requestRestart(Process helper, List<String> command) throws IOException {
        try (var out = new DataOutputStream(new BufferedOutputStream(helper.getOutputStream()))) {
            out.writeUTF(Path.of("").toAbsolutePath().toString());
            out.writeInt(command.size());
            for (String arg : command) out.writeUTF(arg);
        }
    }

    private static ProcessBuilder readRestart() {
        // Keep the installer's standard input handle valid through CreateProcess on Windows.
        // The parent closes the write end of the pipe immediately after sending argv.
        try {
            var in = new DataInputStream(new BufferedInputStream(System.in));
            File cwd = new File(in.readUTF());
            int count = in.readInt();
            if (!cwd.isDirectory() || count < 2 || count > 16384) return null;
            List<String> args = new ArrayList<>();
            for (int i=0;i<count;i++) args.add(in.readUTF());
            // Use the same JDK without javaw's modal startup-error dialog.
            Path exe = Path.of(args.getFirst());
            Path console = exe.resolveSibling("java.exe");
            if (File.separatorChar == '\\' && exe.getFileName().toString().equalsIgnoreCase("javaw.exe")
                    && Files.isRegularFile(console)) args.set(0, console.toString());
            return new ProcessBuilder(args).directory(cwd).redirectErrorStream(true);
        } catch (IOException incomplete) {
            return null;
        }
    }

    // Never log arbitrary output: even an exception message can contain session arguments.
    private static void diagnose(Process game, AtomicReference<String> diagnostic) {
        try (var stream = game.getInputStream()) {
            byte[] buffer = new byte[4096];
            String tail = "";
            int n;
            var markers = List.of("Could not find or load main class", "ClassNotFoundException",
                    "NoClassDefFoundError", "UnsatisfiedLinkError", "FindException", "AccessDeniedException",
                    "NoSuchFileException", "Unrecognized VM option", "Unrecognized option",
                    "Could not reserve enough space", "OutOfMemoryError", "Invalid maximum heap size",
                    "UnsupportedClassVersionError", "Error occurred during initialization of boot layer");
            int remaining = 1024 * 1024;
            while (remaining > 0 && (n = stream.read(buffer)) != -1) {
                remaining -= n;
                String s = tail + new String(buffer, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                for (String marker : markers) {
                    if (s.contains(marker)) {
                        diagnostic.set(marker);
                        remaining = 0;
                        break;
                    }
                }
                tail = s.substring(Math.max(0, s.length()-64));
            }
            stream.transferTo(OutputStream.nullOutputStream());
        } catch (IOException ignored) { }
    }

    private static void verify(Path dir, List<Pack.Entry> entries) throws IOException {
        for (var e : entries) {
            verify(dir.resolve(e.name()),e.size(),e.hash());
        }
    }

    private static void verify(Path file, long size, String hash) throws IOException {
        if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) ||
                Files.size(file) != size || !Pack.hash(file).equals(hash))
            throw new IOException("File changed before installation: "+file.getFileName());
    }

    public static void apply(Path mods, Path stage) throws Exception {
        apply(mods, stage, true);
    }

    private static void apply(Path mods, Path stage, boolean confirmed) throws Exception {
        var entries = Pack.decode(Files.readAllBytes(stage.resolve("index")));
        verify(stage,entries);
        var keep = Pack.decode(Files.readAllBytes(stage.resolve("keep")));
        var move = Pack.decodeBackups(Files.readAllBytes(stage.resolve("move")));
        Path selection = stage.resolve("remove");
        var removals = Files.notExists(selection,LinkOption.NOFOLLOW_LINKS) ? List.<Pack.Backup>of()
                : Pack.decodeBackups(Files.readAllBytes(selection));
        if (!move.containsAll(removals)) throw new IOException("Invalid mod backup plan");
        verify(mods,keep);
        // The launcher may add copies while the game is shutting down. Recheck ownership
        // and hashes, but never accept a changed planned backup or a newly occupied target.
        var manifest = new ArrayList<>(keep);
        manifest.addAll(entries);
        var plannedDuplicates = move.stream().filter(entry -> !removals.contains(entry)).toList();
        var duplicates = ModInventory.backups(mods, manifest, entries, stage, plannedDuplicates);
        ModInventory.validateRemovals(mods,removals,duplicates,keep,entries,stage);
        var current = new ArrayList<>(duplicates);
        current.addAll(removals);
        // Never expand an interactive plan after the player has approved it.
        if ((confirmed && current.size() != move.size()) || !new HashSet<>(current).containsAll(move))
            throw new IOException("File changed before installation");
        // The inventory scan can take time on large packs. Check the final plan before moving anything.
        verify(stage,entries);
        verify(mods,keep);
        for (var entry : current) verify(mods.resolve(entry.name()),entry.size(),entry.hash());
        move = current;
        Path backup = stage.resolve("backup");
        if (!move.isEmpty()) Files.createDirectory(backup);
        List<Path> moved = new ArrayList<>(), installed = new ArrayList<>();
        try {
            for (var e : move) {
                Path old = mods.resolve(e.name());
                Files.move(old,backup.resolve(e.name()));
                moved.add(old);
                System.out.println("Backup: "+e.name()+" -> "+backup);
            }
            for (var entry : entries) {
                Path target = mods.resolve(entry.name());
                Files.move(stage.resolve(entry.name()),target);
                installed.add(target);
                System.out.println("Installed: "+entry.name());
            }
        } catch (Exception failure) {
            for (Path path : installed) {
                try {
                    Files.move(path,stage.resolve(path.getFileName()));
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            for (Path path : moved) {
                try {
                    Files.move(backup.resolve(path.getFileName()),path);
                    System.out.println("Restored: "+path);
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
        BackupRetention.completed(stage, move);
    }

    public static void main(String[] args) throws Exception {
        Path here = Path.of("").toAbsolutePath();
        if (args.length == 2 && (args[0].equals("install") || args[0].equals("install-confirmed"))
                && here.getFileName().toString().startsWith(".minezone-stage-")) {
            var parent = ProcessHandle.of(Long.parseLong(args[1]));
            System.out.println("Installer ready. Waiting for game exit");
            Files.createFile(here.resolve("installer.ready"));
            ProcessBuilder restart = readRestart();
            if (parent.isPresent()) parent.get().onExit().get(1,TimeUnit.DAYS);
            System.out.println("Game exited. Verifying update");
            apply(here.getParent().resolve("mods"), here, args[0].equals("install-confirmed"));
            if (restart != null) {
                try {
                    Process game = restart.start();
                    System.out.println("Started game JVM, pid="+game.pid());
                    // Keep the output reader alive so the game's console never becomes a broken pipe.
                    var diagnostic = new AtomicReference<String>();
                    Thread diagnostics = Thread.ofPlatform().name("Minezone restart output").daemon(false)
                            .start(() -> diagnose(game, diagnostic));
                    if (game.waitFor(15,TimeUnit.SECONDS)) {
                        diagnostics.join(1000);
                        if (game.exitValue() != 0 && diagnostic.get() != null)
                            System.err.println("Restart diagnostic: " + diagnostic.get());
                        System.out.println("Early exit " + game.exitValue());
                    } else System.out.println("Game JVM still running after 15 seconds");
                } catch (IOException | RuntimeException failure) {
                    System.err.println("Restart failed ("+failure.getClass().getSimpleName()+"). Start manually.");
                }
            }
        } else if (args.length == 3 && args[0].equals("preload")) {
            try {
                Class.forName("com.electronwill.nightconfig.toml.TomlParser");
            } catch (ClassNotFoundException standalone) {
                var dir = Files.createTempDirectory("minezone-parser-");
                dir.toFile().deleteOnExit();
                String cp = withParser(System.getProperty("java.class.path"), dir);
                for (String lib : List.of("core","toml")) dir.resolve("minezone-"+lib+".bin").toFile().deleteOnExit();
                int status = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                    "-cp",cp,Installer.class.getName(),"preload",args[1],args[2]).inheritIO().start().waitFor();
                if (status != 0) throw new IOException("Preload failed");
                return;
            }
            var peer = Objects.requireNonNull(profile(here,args[1],Integer.parseInt(args[2])));
            var mods = here.resolve("mods");
            var raw = peer.manifest();
            var manifest = Pack.decode(raw);
            var list = UpdatePeer.missing(mods,raw);
            if (!list.isEmpty() || !ModInventory.backups(mods,manifest,list,null).isEmpty())
                apply(mods,stage(mods,peer,manifest,list,n -> {}));
        } else throw new IllegalArgumentException("Expected preload HOST PORT");
        System.out.println("Minezone update complete");
    }
}
