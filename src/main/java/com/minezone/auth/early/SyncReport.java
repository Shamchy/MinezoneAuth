package com.minezone.auth.early;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.custom.CustomQueryAnswerPayload;

/** Only a coarse status travels over the login connection. File details require trusted TLS. */
public enum SyncReport implements CustomQueryAnswerPayload {
    CLEAN, UPDATE, DUPLICATES, FAILED;

    private static final int MAGIC = 0x4d5a5301;

    @Override public void write(FriendlyByteBuf buf) {
        buf.writeInt(MAGIC);
        buf.writeByte(ordinal());
    }

    /** The first byte is Minecraft's nullable payload marker. */
    public static SyncReport tryRead(FriendlyByteBuf buf) {
        int start = buf.readerIndex();
        if (buf.readableBytes() != 6 || buf.getUnsignedByte(start) != 1
                || buf.getInt(start + 1) != MAGIC) return null;
        int code = buf.getUnsignedByte(start + 5);
        if (code >= values().length) return null;
        buf.skipBytes(6);
        return values()[code];
    }
}
