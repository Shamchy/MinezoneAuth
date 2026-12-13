package com.minezone.auth.early;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.custom.CustomQueryPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.HexFormat;

public record LoginOffer(String pin, String ticket, byte[] index) implements CustomQueryPayload {
    // Keep updates_v1 byte-for-byte compatible. Legacy peers echo the entire ticket.
    // MZPORT01 + unsigned big-endian port + 176 random bits.
    private static final String PORT_TAG = "4d5a504f52543031";

    static String issueTicket(java.security.SecureRandom random, int port) {
        byte[] key = new byte[32];
        random.nextBytes(key);
        if (port != 0) {
            java.nio.ByteBuffer.wrap(key).put(HexFormat.of().parseHex(PORT_TAG)).putShort((short)port);
        }
        return HexFormat.of().formatHex(key);
    }

    public int updatePort(int gamePort) {
        if (!ticket.startsWith(PORT_TAG)) return gamePort;
        int port = Integer.parseInt(ticket.substring(16, 20), 16);
        return port == 0 ? gamePort : port;
    }

    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("minezoneauth","updates_v1");

    public ResourceLocation id() { return ID; }
    public void write(FriendlyByteBuf buf) {
        buf.writeBytes(HexFormat.of().parseHex(pin + ticket));
        buf.writeByteArray(index);
    }
    public static LoginOffer read(FriendlyByteBuf buf) {
        byte[] pin = new byte[32], ticket = new byte[32];
        buf.readBytes(pin).readBytes(ticket);
        var hex = HexFormat.of();
        return new LoginOffer(hex.formatHex(pin),hex.formatHex(ticket),buf.readByteArray(Pack.MAX_INDEX));
    }
    @Override public String toString() { return "Minezone update offer"; }
}
