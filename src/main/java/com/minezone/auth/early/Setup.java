package com.minezone.auth.early;

import java.nio.file.*;
import java.util.*;
import java.security.*;

public final class Setup {
    private static String random() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !args[0].matches("[a-zA-Z0-9._-]+") ||
                Integer.parseInt(args[1]) < 1 || Integer.parseInt(args[1]) > 65535)
            throw new IllegalArgumentException("Expected HOST PORT");
        Path root=Files.createDirectory(Path.of("minezone-setup-"+args[0]+"-"+args[1]));
        Path server=Files.createDirectories(root.resolve("server/config/minezoneauth"));
        Path client=Files.createDirectories(root.resolve("client/config/minezoneauth"));
        generate(server,client,args[0],Integer.parseInt(args[1]));
        System.out.println("Generated "+root+". Distribute only the client directory to players.");
    }

    public static void initialize(Path server) throws Exception {
        if (Files.exists(server.resolve("host.properties"))) return;
        if (Files.exists(server.resolve("host.p12"))) throw new IllegalStateException("Missing host.properties for existing key");
        generate(server,null,null,0);
    }

    private static void generate(Path server, Path client, String host, int port) throws Exception {
        Files.createDirectories(server.resolve("client-updates"));
        String password=random(), token=random();
        Path store=server.resolve("host.p12");
        var builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","keytool").toString(),
            "-genkeypair","-alias","mz","-keyalg","EC","-dname","CN=MineZone","-validity","1095",
            "-storetype","PKCS12","-keystore",store.toString(),"-storepass:env","MZ_STORE_PASS");
        builder.environment().put("MZ_STORE_PASS",password);
        Process tool = builder.inheritIO().start();
        if (!tool.waitFor(30,java.util.concurrent.TimeUnit.SECONDS)) {
            tool.destroyForcibly();
            throw new IllegalStateException("keytool timeout");
        }
        if (tool.exitValue()!=0) throw new IllegalStateException("keytool failed");
        var keys=KeyStore.getInstance(store.toFile(),password.toCharArray());
        var pin=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("mz").getEncoded()));
        Files.writeString(server.resolve("host.properties"),"password="+password+"\ntoken="+token+"\n");
        if (client != null) Files.writeString(client.resolve("servers.properties"),host.toLowerCase(Locale.ROOT)+"@"+port+"="+pin+" "+token+"\n");
    }
}
