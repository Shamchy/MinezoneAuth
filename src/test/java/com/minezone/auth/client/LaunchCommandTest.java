package com.minezone.auth.client;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class LaunchCommandTest {
    private static final String BOOT = "cpw.mods.bootstraplauncher.BootstrapLauncher";
    private static final String WRAPPED = "com.modrinth.theseus.MinecraftLaunch " + BOOT;
    private static final List<String> ARGS = List.of("--username","Test","--version","NeoForge 21.1.268",
            "--gameDir","D:\\Игры и тесты\\MineZone","--accessToken","test-only","--clientId","",
            "--fullscreen","--quickPlayPath","D:\\Quick Play\\launch.json","--launchTarget","forgeclient");

    @Test public void curseForgeAndStandalonePreserveFields() {
        var result = LaunchCommand.recoverGame(BOOT+" "+String.join(" ",ARGS), null);
        assertEquals(BOOT,result.getFirst());
        assertEquals(ARGS,result.subList(1,result.size()));
    }

    @Test public void theseusPreservesExactArgumentsWithoutIpc() {
        var result = LaunchCommand.recoverGame(WRAPPED+" "+String.join(" ",ARGS), String.join("\u001f",ARGS));
        assertEquals(BOOT,result.getFirst());
        assertEquals(ARGS,result.subList(1,result.size()));
    }

    @Test public void refuseMismatchedOrIncompleteArguments() {
        String args=" "+String.join(" ",ARGS);
        assertTrue(LaunchCommand.recoverGame(WRAPPED+args,"other").isEmpty());
        assertTrue(LaunchCommand.recoverGame("unknown.Main"+args,null).isEmpty());
        assertTrue(LaunchCommand.recoverGame(BOOT+args+" --gameDir other",null).isEmpty());
        assertTrue(LaunchCommand.recoverGame(BOOT+args+" --unknown arg",null).isEmpty());
        assertTrue(LaunchCommand.recoverGame(BOOT+" --launchTarget forgeclient",null).isEmpty());
    }
}
