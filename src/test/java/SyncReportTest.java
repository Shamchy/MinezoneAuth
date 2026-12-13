package com.minezone.auth.early;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.login.ServerboundCustomQueryAnswerPacket;
import org.junit.Test;

import java.security.SecureRandom;

import static org.junit.Assert.*;

public class SyncReportTest {
    @Test public void decodesRealLoginAnswerEncoding() {
        SyncReport expected = SyncReport.UPDATE;
        FriendlyByteBuf buf = encode(expected);
        try {
            assertEquals(42, buf.readVarInt());
            assertEquals(expected, SyncReport.tryRead(buf));
            assertFalse(buf.isReadable());
        } finally {
            buf.release();
        }
    }

    @Test public void leavesOldAndMalformedRepliesToTheVanillaDecoder() {
        FriendlyByteBuf legacy = encode(null);
        try {
            assertEquals(42, legacy.readVarInt());
            assertIgnored(legacy);
        } finally {
            legacy.release();
        }

        FriendlyByteBuf malformed = encode(SyncReport.CLEAN);
        try {
            assertEquals(42, malformed.readVarInt());
            int payloadStart = malformed.readerIndex();
            malformed.setByte(payloadStart, 2);
            assertIgnored(malformed);
            malformed.setByte(payloadStart, 1);
            malformed.setByte(payloadStart + 5, 4);
            assertIgnored(malformed);
            malformed.setByte(payloadStart + 5, 0);
            assertEquals(SyncReport.CLEAN,SyncReport.tryRead(malformed));
            malformed.readerIndex(payloadStart);
            malformed.setByte(payloadStart + 1, 0);
            assertIgnored(malformed);
            malformed.setByte(payloadStart + 1, 0x4d);
            malformed.writeByte(0);
            assertIgnored(malformed);
        } finally {
            malformed.release();
        }
    }

    @Test public void noFileDetailsInLoginResponse() {
        for (var status : SyncReport.values()) {
            var buf = encode(status);
            try {
                buf.readVarInt();
                assertEquals(6,buf.readableBytes());
                assertEquals(status,SyncReport.tryRead(buf));
            } finally { buf.release(); }
        }
    }

    @Test public void advertisesReportsWithoutChangingPortCompatibility() {
        String oldTicket = "4d5a504f52543031" + "4885" + "00".repeat(22);
        LoginOffer oldSeparatePort = new LoginOffer("", oldTicket, new byte[0]);
        LoginOffer oldGamePort = new LoginOffer("", "00".repeat(32), new byte[0]);
        assertFalse(oldSeparatePort.supportsReports());
        assertFalse(oldGamePort.supportsReports());
        assertEquals(18565, oldSeparatePort.updatePort(25565));
        assertEquals(25565, oldGamePort.updatePort(25565));

        SecureRandom random = new SecureRandom();
        for (int port : new int[]{0, 18565}) {
            String ticket = LoginOffer.issueTicket(random, port);
            LoginOffer offer = new LoginOffer("", ticket, new byte[0]);
            assertEquals(64, ticket.length());
            assertTrue(offer.supportsReports());
            assertEquals(port == 0 ? 25565 : port, offer.updatePort(25565));
        }
    }

    private static FriendlyByteBuf encode(SyncReport report) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        ServerboundCustomQueryAnswerPacket.STREAM_CODEC.encode(buf,
                new ServerboundCustomQueryAnswerPacket(42, report));
        return buf;
    }

    private static void assertIgnored(FriendlyByteBuf buf) {
        int before = buf.readerIndex();
        assertNull(SyncReport.tryRead(buf));
        assertEquals(before, buf.readerIndex());
    }
}
