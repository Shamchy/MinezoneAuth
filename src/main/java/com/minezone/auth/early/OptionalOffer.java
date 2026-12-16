package com.minezone.auth.early;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.custom.CustomQueryPayload;
import net.minecraft.resources.ResourceLocation;

/** Separate login query so older clients can acknowledge it without reading the catalog. */
public record OptionalOffer(byte[] data) implements CustomQueryPayload {
    public static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("minezoneauth", "optional_updates_v1");

    public OptionalOffer {
        if (data.length < 4 || data.length > Pack.MAX_INDEX)
            throw new IllegalArgumentException("Invalid optional catalog size");
        data = data.clone();
    }

    @Override public byte[] data() { return data.clone(); }

    @Override public ResourceLocation id() { return ID; }

    @Override public void write(FriendlyByteBuf buf) { buf.writeByteArray(data); }

    public static OptionalOffer read(FriendlyByteBuf buf) {
        var offer = new OptionalOffer(buf.readByteArray(Pack.MAX_INDEX));
        if (buf.isReadable()) throw new IllegalArgumentException("Trailing optional catalog data");
        return offer;
    }
}
