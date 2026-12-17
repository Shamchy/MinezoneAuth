package com.minezone.auth.early;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import java.util.function.LongConsumer;

public record UpdatePeer(String host, int port, String pin, String token) {
    @Override public String toString() { return "UpdatePeer[" + host + ":" + port + "]"; }
    public UpdatePeer {
        if (!pin.matches("[a-f0-9]{64}") || !token.matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid Minezone update profile");
    }

    private SSLSocketFactory factory() throws Exception {
        var ssl = SSLContext.getInstance("TLSv1.3");
        ssl.init(null, new TrustManager[]{new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain,String type) throws CertificateException {
                throw new CertificateException();
            }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            public void checkServerTrusted(X509Certificate[] chain,String type) throws CertificateException {
                chain[0].checkValidity();
                try {
                    byte[] digest = MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded());
                    if (!MessageDigest.isEqual(digest, HexFormat.of().parseHex(pin)))
                        throw new CertificateException("Minezone certificate mismatch");
                } catch (NoSuchAlgorithmException e) { throw new CertificateException(e); }
            }
        }}, null);
        return ssl.getSocketFactory();
    }

    private void get(String id, long expected, OutputStream target, LongConsumer progress) throws Exception {
        get(id, expected, target, progress, null, null);
    }

    private void get(String id, long expected, OutputStream target, LongConsumer progress, String fileName,
                     DownloadJournal journal)
            throws Exception {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 6000);
            socket.setSoTimeout(15000);
            new DataOutputStream(socket.getOutputStream()).writeInt(Pack.MAGIC);
            try (var tls = (SSLSocket) factory().createSocket(socket, host, port, true)) {
                tls.setEnabledProtocols(new String[]{"TLSv1.3"});
                tls.setSoTimeout(15000);
                tls.startHandshake();
                tls.getOutputStream().write(HexFormat.of().parseHex(token + id));
                var in = new DataInputStream(tls.getInputStream());
                long left;
                try {
                    left = in.readLong();
                } catch (EOFException cause) {
                    throw new IncompleteResponseException(fileName, "Connection closed before the response header", cause);
                }
                if (expected < 0 ? left < 4 || left > Pack.MAX_INDEX : left != expected) {
                    String file = fileName == null ? "" : " for " + fileName;
                    throw new IOException("Unexpected response size" + file + ": " + left);
                }
                byte[] buffer = new byte[DownloadJournal.BLOCK];
                while (left > 0) {
                    int wanted = (int)Math.min(buffer.length, left);
                    int n = journal == null ? in.read(buffer, 0, wanted) : in.readNBytes(buffer, 0, wanted);
                    if (n < 0 || (journal != null && n != wanted)) {
                        throw new IncompleteResponseException(fileName,
                                "Connection closed with " + (left - Math.max(n, 0)) + " response bytes still expected", null);
                    }
                    if (journal != null) journal.record(buffer, n);
                    target.write(buffer,0,n);
                    left -= n;
                    progress.accept(n);
                }
            }
        }
    }

    public void reportMissing(BitSet missing) throws Exception {
        if (missing.length() > 512) throw new IllegalArgumentException("Invalid update report");
        String mask = HexFormat.of().formatHex(Arrays.copyOf(missing.toByteArray(),64));
        get(Pack.DETAILS+mask,0,OutputStream.nullOutputStream(),n -> {});
    }

    public void reportFailure() throws Exception {
        get(Pack.FAILURE,0,OutputStream.nullOutputStream(),n -> {});
    }

    public byte[] manifest() throws Exception {
        var index = new ByteArrayOutputStream();
        get(Pack.INDEX,-1,index,n -> {});
        return index.toByteArray();
    }

    public byte[] optionalManifest() throws Exception {
        var index = new ByteArrayOutputStream();
        get(Pack.OPTIONAL_INDEX,-1,index,n -> {});
        return index.toByteArray();
    }

    public List<Pack.Entry> check(Path mods) throws Exception {
        return missing(mods,manifest());
    }

    public static List<Pack.Entry> missing(Path mods, byte[] index) throws Exception {
        List<Pack.Entry> needed = new ArrayList<>();
        for (var entry : Pack.decode(index)) {
            if (!current(mods, entry)) needed.add(entry);
        }
        return List.copyOf(needed);
    }

    public static boolean current(Path mods, Pack.Entry entry) throws java.io.IOException {
        Path local = mods.resolve(entry.name());
        return Files.isRegularFile(local, LinkOption.NOFOLLOW_LINKS)
                && Files.size(local) == entry.size() && Pack.hash(local).equals(entry.hash());
    }

    public void download(Pack.Entry e, Path stage, LongConsumer progress) throws Exception {
        download(e, stage, progress, null);
    }

    void download(Pack.Entry e, Path stage, LongConsumer progress, DownloadJournal journal) throws Exception {
        Path file = stage.resolve(journal == null ? e.name() : e.name() + ".part");
        try (var out = Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)) {
            get(e.hash(),e.size(),out,progress,e.name(),journal);
        }
        if (!Pack.hash(file).equals(e.hash())) throw new IOException("SHA-256 mismatch: "+e.name());
        try (var jar = new java.util.jar.JarFile(file.toFile())) {
            if (jar.size() == 0) throw new IOException("Empty jar");
        }
        if (journal != null) Files.move(file, stage.resolve(e.name()));
    }

    public static final class IncompleteResponseException extends EOFException {
        private final String fileName;

        private IncompleteResponseException(String fileName, String message, EOFException cause) {
            super(fileName == null ? message : message + " for " + fileName);
            this.fileName = fileName;
            if (cause != null) initCause(cause);
        }

        public String fileName() { return fileName; }
    }
}
