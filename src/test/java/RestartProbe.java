import com.minezone.auth.client.LaunchCommand;
import com.minezone.auth.early.*;
import java.util.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/** Self-contained two-JVM test with no Minecraft account or live instance. */
public class RestartProbe {
    public static void main(String[] args) throws Exception {
        Path cwd=Path.of("").toAbsolutePath();
        if (args.length==0) {
            var modes = new ArrayList<>(List.of("restart","modrinth","argfile","early-exit","cancel","failed"));
            if (java.io.File.separatorChar == '/') modes.add("hangup");
            for (String mode:modes) {
                Path root=Files.createTempDirectory("Minezone test ").toRealPath();
                boolean windowed = java.io.File.separatorChar == '\\' && mode.equals("restart");
                String exe=Path.of(System.getProperty("java.home"),"bin",windowed ? "javaw.exe" : "java").toString();
                String cp=String.join(java.io.File.pathSeparator, java.util.stream.Stream.of(
                    RestartProbe.class, Installer.class, com.sun.jna.Native.class,
                    com.sun.jna.platform.win32.Shell32Util.class).map(c -> {
                        try { return Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(); }
                        catch(Exception e) { throw new IllegalStateException(e); }
                    }).toList());
                // The shutdown installer rechecks mod metadata using the packaged parser.
                var parser = RestartProbe.class.getResource("/META-INF/minezone-preload/core.bin");
                cp += java.io.File.pathSeparator + Path.of(Objects.requireNonNull(parser).toURI())
                        .getParent().getParent().getParent();
                var cmd = new ArrayList<>(List.of(exe));
                if (mode.equals("argfile")) {
                    Files.writeString(root.resolve("vm.args"), "-Dprobe=ok -cp \"" + cp.replace('\\','/') + "\"");
                    cmd.add("@vm.args");
                } else cmd.addAll(List.of("-cp",cp));
                if (mode.equals("modrinth")) {
                    var manifest = new java.util.jar.Manifest();
                    manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
                    manifest.getMainAttributes().putValue("Premain-Class", "com.modrinth.theseus.MinecraftLaunch");
                    Path agent = root.resolve("theseus-123.jar");
                    try (var jar = new java.util.jar.JarOutputStream(Files.newOutputStream(agent), manifest)) {
                        String path = "com/modrinth/theseus/MinecraftLaunch.class";
                        jar.putNextEntry(new java.util.jar.JarEntry(path));
                        try (var in = RestartProbe.class.getResourceAsStream("/"+path)) { in.transferTo(jar); }
                    }
                    cmd.add("-javaagent:" + agent);
                    cmd.add("-Dmodrinth.internal.ipc.port=12345");
                    cmd.add("com.modrinth.theseus.MinecraftLaunch");
                }
                cmd.addAll(List.of(RestartProbe.class.getName(),"--gameDir",root.toString(),"--launchTarget","forgeclient",mode,"with spaces & % !","x".repeat(15000),""));
                var proc=new ProcessBuilder(cmd).directory(root.toFile()).inheritIO().start();
                if (!proc.waitFor(30,TimeUnit.SECONDS) || proc.exitValue()!=0) throw new AssertionError(mode);
                Path log=root.resolve(".minezone-stage-test/install.log");
                for(int i=0;i<200;i++) {
                    if(Files.exists(log) && Files.readString(log).contains(mode.equals("failed")?"File changed":"Minezone update complete")) break;
                    Thread.sleep(100);
                }
                String result=Files.readString(log);
                if ((!mode.equals("early-exit") && result.contains("Restart diagnostic:")) ||
                        result.contains("x".repeat(40)) || Files.exists(root.resolve("ran"))!=List.of("restart","modrinth","argfile").contains(mode) ||
                        (mode.equals("early-exit") && (!result.contains("ClassNotFoundException") || !result.contains("Early exit 1"))) ||
                        (!mode.equals("failed") && !result.contains("Minezone update complete")) ||
                        (mode.equals("failed") && !result.contains("File changed"))) throw new AssertionError(mode+" "+result);
                System.out.println("PASS: "+mode+" (long command, spaces, empty argument)");
            }
            return;
        }
        if(args.length!=8 || !args[0].equals("--gameDir") || !cwd.equals(Path.of(args[1])) ||
                !args[2].equals("--launchTarget") || !args[3].equals("forgeclient")) throw new AssertionError("Profile changed");
        args = Arrays.copyOfRange(args,4,args.length);
        if(args.length!=4 || !args[1].equals("with spaces & % !") || args[2].length()!=15000 || !args[3].isEmpty())
            throw new AssertionError("Arguments changed");
        Path mods=cwd.resolve("mods"), stage=cwd.resolve(".minezone-stage-test");
        if(Files.exists(stage)) {
            if (args[0].equals("restart") && java.io.File.separatorChar == '\\' &&
                    !ProcessHandle.current().info().command().orElseThrow().endsWith("java.exe")) throw new AssertionError();
            if (args[0].equals("modrinth") && (System.getProperty("modrinth.internal.ipc.port") != null ||
                    System.getProperty("probe.theseus") != null))
                throw new AssertionError("Replayed stale IPC port");
            if (args[0].equals("argfile") && !"ok".equals(System.getProperty("probe"))) throw new AssertionError();
            if (args[0].equals("early-exit")) {
                System.err.println("ClassNotFoundException: "+args[2]);
                System.exit(1);
            }
            if (!Files.readString(mods.resolve("update.jar")).equals("new")) throw new AssertionError();
            System.err.println("Optional dependency: ClassNotFoundException");
            Files.createFile(cwd.resolve("ran"));
            return;
        }
        Files.createDirectory(mods);
        Files.createDirectory(stage);
        var file=Files.writeString(stage.resolve("update.jar"),"new");
        Files.write(stage.resolve("index"),Pack.encode(List.of(new Pack.Entry("update.jar",3,Pack.hash(file)))));
        for(String name:List.of("move","keep")) Files.write(stage.resolve(name),Pack.encode(List.of()));
        if(args[0].equals("failed")) Files.writeString(file,"bad");
        var helper=Installer.prepare(stage);
        if (!Files.isRegularFile(stage.resolve("installer.ready")) || Files.exists(stage.resolve("backup")))
            throw new AssertionError("Installer must be ready and waiting before exit");
        if (args[0].equals("hangup")) {
            // Terminal closes as soon as the user chooses exit without relaunch.
            helper.getOutputStream().close();
            if (new ProcessBuilder("/bin/kill", "-HUP", Long.toString(helper.pid())).start().waitFor() != 0)
                throw new AssertionError("Could not simulate terminal hangup");
            if (helper.waitFor(150, TimeUnit.MILLISECONDS))
                throw new AssertionError("Installer exited on hangup: " + helper.exitValue());
        } else if(args[0].equals("cancel")) helper.getOutputStream().close();
        else {
            if (args[0].equals("argfile")) Files.delete(cwd.resolve("vm.args"));
            var command = LaunchCommand.current();
            if (command.size() < 4 || !command.subList(command.size()-4, command.size()).equals(Arrays.asList(args)))
                throw new AssertionError("Launch argument capture failed, count="+command.size());
            Installer.requestRestart(helper,command);
        }
    }
}
