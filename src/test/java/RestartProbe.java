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
            for (String mode:List.of("restart","cancel","failed")) {
                Path root=Files.createTempDirectory("Minezone test ");
                String exe=Path.of(System.getProperty("java.home"),"bin","java").toString();
                String cp=String.join(java.io.File.pathSeparator, java.util.stream.Stream.of(
                    RestartProbe.class, Installer.class, com.sun.jna.Native.class,
                    com.sun.jna.platform.win32.Shell32Util.class).map(c -> {
                        try { return Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(); }
                        catch(Exception e) { throw new IllegalStateException(e); }
                    }).toList());
                var proc=new ProcessBuilder(exe,"-cp",cp,RestartProbe.class.getName(),mode,
                    "with spaces & % !","x".repeat(15000),"").directory(root.toFile()).inheritIO().start();
                if (!proc.waitFor(30,TimeUnit.SECONDS) || proc.exitValue()!=0) throw new AssertionError(mode);
                Path log=root.resolve(".minezone-stage-test/install.log");
                for(int i=0;i<200;i++) {
                    if(Files.exists(log) && Files.readString(log).contains(mode.equals("failed")?"File changed":"Minezone update complete")) break;
                    Thread.sleep(100);
                }
                String result=Files.readString(log);
                if (result.contains("x".repeat(40)) || Files.exists(root.resolve("ran"))!=mode.equals("restart") ||
                        (!mode.equals("failed") && !result.contains("Minezone update complete")) ||
                        (mode.equals("failed") && !result.contains("File changed"))) throw new AssertionError(mode+" "+result);
                System.out.println("PASS: "+mode+" (long command, spaces, empty argument)");
            }
            return;
        }
        if(args.length!=4 || !args[1].equals("with spaces & % !") || args[2].length()!=15000 || !args[3].isEmpty())
            throw new AssertionError("Arguments changed");
        Path mods=cwd.resolve("mods"), stage=cwd.resolve(".minezone-stage-test");
        if(Files.exists(stage)) {
            if (!Files.readString(mods.resolve("update.jar")).equals("new")) throw new AssertionError();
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
        if(args[0].equals("cancel")) helper.getOutputStream().close();
        else {
            var command = LaunchCommand.current();
            if (command.size() < 4 || !command.subList(command.size()-4, command.size()).equals(Arrays.asList(args)))
                throw new AssertionError("Launch argument capture failed, count="+command.size());
            Installer.requestRestart(helper,command);
        }
    }
}
