package com.minezone.auth.early;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.custom.CustomQueryPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.HexFormat;

public record LoginOffer(String pin, String ticket, byte[] index) implements CustomQueryPayload {
    // Keep the updates_v1 layout. Legacy peers echo the entire ticket and read the same port.
    // MZPORT01 + unsigned big-endian port + MZR1 + 144 random bits.
    private static final String PORT_TAG = "4d5a504f52543031";
    private static final String REPORT_TAG = "4d5a5231";

    static String issueTicket(java.security.SecureRandom random, int port) {
        byte[] key = new byte[32];
        random.nextBytes(key);
        java.nio.ByteBuffer.wrap(key).put(HexFormat.of().parseHex(PORT_TAG)).putShort((short)port)
                .put(HexFormat.of().parseHex(REPORT_TAG));
        return HexFormat.of().formatHex(key);
    }

    public boolean supportsReports() {
        return ticket.startsWith(PORT_TAG) && ticket.startsWith(REPORT_TAG, PORT_TAG.length() + 4);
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
