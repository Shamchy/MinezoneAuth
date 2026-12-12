package com.minezone.auth;

import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

public final class CryptoUtil {
    private CryptoUtil() {
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

    // ---------- PBKDF2 ----------

    public static String generateSalt() {
        byte[] b = new byte[16];
        RANDOM.nextBytes(b);
        return Base64.getEncoder().encodeToString(b);
    }

    public static String hash(String password, String saltB64) {
        try {
            byte[] salt = Base64.getDecoder().decode(saltB64);
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 65536, 256);
            byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(hash);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public static boolean verify(String password, String saltB64, String expectedHashB64) {
        try {
            byte[] a = Base64.getDecoder().decode(hash(password, saltB64));
            byte[] b = Base64.getDecoder().decode(expectedHashB64);
            return MessageDigest.isEqual(a, b);
        } catch (Exception e) {
            return false;
        }
    }

    // ---------- TOTP (RFC 6238: 30s, 6 digits, HMAC-SHA1) ----------

    public static String generateTotpSecret() {
        byte[] key = new byte[20];
        RANDOM.nextBytes(key);
        return base32Encode(key);
    }

    public static boolean checkTotp(String secretBase32, String code) {
        if (code == null || !code.matches("\\d{6}")) return false;
        int provided;
        try {
            provided = Integer.parseInt(code);
        } catch (NumberFormatException e) {
            return false;
        }
        byte[] key = base32Decode(secretBase32);
        long counter = System.currentTimeMillis() / 1000L / 30L;
        for (long c = counter - 1; c <= counter + 1; c++) {
            if (totpAt(key, c) == provided) return true;
        }
        return false;
    }

    private static int totpAt(byte[] key, long counter) {
        try {
            byte[] msg = new byte[8];
            for (int i = 0; i < 8; i++) {
                msg[7 - i] = (byte) (counter >>> (8 * i));
            }
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(msg);
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            return binary % 1000000;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ---------- Base32 (RFC 4648, no padding) ----------

    public static String base32Encode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bits += 8;
            while (bits >= 5) {
                sb.append(BASE32.charAt((buffer >>> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) {
            sb.append(BASE32.charAt((buffer << (5 - bits)) & 31));
        }
        return sb.toString();
    }

    public static byte[] base32Decode(String input) {
        String t = input == null ? "" : input.replace(" ", "").toUpperCase();
        StringBuilder bits = new StringBuilder();
        for (char c : t.toCharArray()) {
            int v = BASE32.indexOf(c);
            if (v < 0) continue;
            String bin = Integer.toBinaryString(v);
            while (bin.length() < 5) bin = "0" + bin;
            bits.append(bin);
        }
        byte[] out = new byte[bits.length() / 8];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(bits.substring(i * 8, i * 8 + 8), 2);
        }
        return out;
    }
}
