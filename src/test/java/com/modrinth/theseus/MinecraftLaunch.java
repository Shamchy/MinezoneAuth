package com.modrinth.theseus;

/** Offline launcher fixture. A second call would have no launcher to talk to. */
public final class MinecraftLaunch {
    public static void premain(String ignored) {
        System.setProperty("probe.theseus", "active");
    }

    public static void main(String[] args) throws Exception {
        if (!"active".equals(System.getProperty("probe.theseus"))) throw new AssertionError("Missing agent");
        if (java.nio.file.Files.exists(java.nio.file.Path.of(".minezone-stage-test")))
            throw new AssertionError("Replayed launcher handshake");
        String[] game = java.util.Arrays.copyOfRange(args, 1, args.length);
        System.setProperty("modrinth.process.args", String.join("\u001f", game));
        Class.forName(args[0]).getMethod("main", String[].class).invoke(null, (Object) game);
    }
}
