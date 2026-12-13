package com.minezone.auth.early;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.custom.CustomQueryPayload;
import net.minecraft.resources.ResourceLocation;
import java.util.HexFormat;

public record LoginOffer(String pin, String ticket, byte[] index) implements CustomQueryPayload {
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
