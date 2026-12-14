package com.minezone.auth;

import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.util.List;
import static org.junit.Assert.*;

public class LegacyDeliveryTest {
    @Test public void initialOrUnconfirmedManifestIsAlwaysEmpty() {
        var entry = new AuthPayloads.FileEntry("minezoneauth-1.8.2.jar", 1, "0".repeat(40));
        var upgrade = new ServerUpdates.Upgrade(entry, new byte[1]);
        assertTrue(ServerUpdates.legacyManifest("1.8.2", upgrade, false).entries().isEmpty());
        assertTrue(ServerUpdates.legacyManifest("1.8.2", null, true).entries().isEmpty());
        assertEquals(List.of(entry), ServerUpdates.legacyManifest("1.8.2", upgrade, true).entries());
    }

    @Test public void warningPrecedesTheSingleFileAndIsRepeatedOnInfoRequest() {
        var entry = new AuthPayloads.FileEntry("minezoneauth-1.8.2.jar", 1, "0".repeat(40));
        var upgrade = new ServerUpdates.Upgrade(entry, new byte[1]);
        var packets = ServerUpdates.upgradeOffer("1.8.2", upgrade, true);
        assertEquals(2, packets.size());
        var info = (AuthPayloads.InfoList) packets.getFirst();
        assertEquals(ServerUpdates.upgradeWarning(upgrade), info);
        var warning = info.entries().getFirst();
        assertEquals(entry.name(), warning.name());
        assertTrue(warning.title().contains("Windows"));
        assertTrue(warning.title().contains("Моды Xaero удалятся без копии"));
        assertTrue(warning.desc().contains("mods/.updates"));
        assertEquals(List.of(entry), ((AuthPayloads.FileList) packets.getLast()).entries());
        assertEquals(List.of(packets.getLast()), ServerUpdates.upgradeOffer("1.8.2", upgrade, false));
        assertTrue(ServerUpdates.upgradeOffer("1.8.2", null, true).isEmpty());
    }

    @Test public void chunksReassembleToTheExactUpgrade() {
        byte[] bytes = new byte[131073];
        new java.util.Random(1).nextBytes(bytes);
        var entry = new AuthPayloads.FileEntry("minezoneauth-1.8.2.jar", bytes.length, "0".repeat(40));
        var upgrade = new ServerUpdates.Upgrade(entry, bytes);
        var output = new ByteArrayOutputStream();
        upgrade.chunks(chunk -> {
            assertEquals(3, chunk.total());
            assertEquals(output.size() / 65536, chunk.index());
            assertEquals(entry.name(), chunk.name());
            output.writeBytes(chunk.data());
        });
        assertArrayEquals(bytes, output.toByteArray());
    }
}
