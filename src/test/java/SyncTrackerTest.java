import com.minezone.auth.early.SyncTracker;
import com.minezone.auth.early.SyncReport;
import org.junit.After;
import org.junit.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SyncTrackerTest {
    private static final long NOW = 1_767_225_600_000L;
    private static final long GRACE = Duration.ofMinutes(10).toMillis();
    private final UUID player = UUID.randomUUID();

    private static void record(UUID id, String name, List<String> files, boolean duplicates, boolean failed, long now) {
        SyncReport status = failed ? SyncReport.FAILED : duplicates ? SyncReport.DUPLICATES
                : files.isEmpty() ? SyncReport.CLEAN : SyncReport.UPDATE;
        SyncTracker.begin(id,name,status,now);
        if (!files.isEmpty()) SyncTracker.details(id,now,files);
    }

    @Test public void legacyRequestsAreNotInstallationProof() {
        SyncTracker.withoutReport(player,"Miner",NOW);
        SyncTracker.requested(player,"tab.jar",NOW+1);
        SyncTracker.requested(player,"tab.jar",NOW+2);
        assertTrue(SyncTracker.list(null,NOW+3).getFirst().contains("нет отчёта клиента"));
        assertEquals(List.of("tab.jar"),SyncTracker.list("Miner",NOW+3).subList(1,2));
        assertTrue(SyncTracker.alerts(NOW+GRACE).isEmpty());
        SyncTracker.begin(player,"Miner",SyncReport.CLEAN,NOW+GRACE+1);
        assertTrue(SyncTracker.list(null,NOW+GRACE+2).isEmpty());
    }

    @Test public void pendingDetailsAreNotZeroMissingFiles() {
        SyncTracker.begin(player,"Miner",SyncReport.UPDATE,NOW);
        assertTrue(SyncTracker.list(null,NOW).getFirst().contains("список файлов ещё не получен"));
        SyncTracker.details(player,NOW,List.of("tab.jar"));
        assertTrue(SyncTracker.list(null,NOW).getFirst().contains("неактуальных файлов 1"));
    }

    @After
    public void clearReports() {
        SyncTracker.clear();
    }

    @Test
    public void firstDiscrepancyWaitsAndCleanReportResolvesIt() {
        record(player, "Miner", List.of("map.jar"), false, false, NOW);
        assertTrue(SyncTracker.list("miner", NOW).contains("map.jar"));
        assertTrue(SyncTracker.alerts(NOW + GRACE - 1).isEmpty());
        assertTrue(SyncTracker.alerts(NOW + GRACE).getFirst().contains("не подтверждено"));
        assertTrue(SyncTracker.alerts(NOW + GRACE + 1).isEmpty());

        record(player, "Miner", List.of(), false, false, NOW + GRACE + 2);
        assertTrue(SyncTracker.list(null, NOW + GRACE + 2).isEmpty());
    }

    @Test
    public void repeatedDiscrepancyAndFailureEachAlertOnce() {
        record(player, "Miner", List.of("world.jar", "map.jar"), true, false, NOW);
        record(player, "Miner", List.of("map.jar", "world.jar"), true, false, NOW + 100);
        String repeated = SyncTracker.alerts(NOW + 100).getFirst();
        assertTrue(repeated.contains("повторное расхождение"));
        assertTrue(repeated.contains("есть дубликаты"));
        assertTrue(SyncTracker.alerts(NOW + 101).isEmpty());

        SyncTracker.failed(player, NOW + 100, NOW + 102);
        assertTrue(SyncTracker.alerts(NOW + 102).getFirst().contains("сбой проверки или обновления"));
        assertTrue(SyncTracker.list("Miner", NOW + 102).contains("map.jar, world.jar"));
        assertTrue(SyncTracker.alerts(NOW + 103).isEmpty());
    }

    @Test
    public void failedDownloadForOlderOrResolvedAttemptIsIgnored() {
        record(player, "Miner", List.of("map.jar"), false, false, NOW);
        record(player, "Miner", List.of("world.jar"), false, false, NOW + 100);
        SyncTracker.failed(player, NOW, NOW + 101);
        assertTrue(SyncTracker.alerts(NOW + 101).isEmpty());
        assertTrue(SyncTracker.list("Miner", NOW + 101).contains("world.jar"));

        record(player, "Miner", List.of(), false, false, NOW + 102);
        SyncTracker.failed(player, NOW + 100, NOW + 103);
        assertTrue(SyncTracker.list(null, NOW + 103).isEmpty());
    }

    @Test
    public void explicitFailureWithUnknownFilesAlertsWithoutWaiting() {
        record(player, "Miner", List.of(), false, true, NOW);
        assertEquals(1, SyncTracker.alerts(NOW).size());
        assertTrue(SyncTracker.alerts(NOW + 1).isEmpty());
        record(player, "Miner", List.of(), false, false, NOW + 2);
        record(player, "Miner", List.of(), false, true, NOW + 3);
        assertTrue(SyncTracker.alerts(NOW + 3).isEmpty());
    }

    @Test
    public void reportsAndAlertsAreBoundedAndReportsExpire() {
        for (int i = 0; i <= 500; i++) {
            record(new UUID(0, i), "Miner" + i, List.of("map.jar"), false, true, NOW);
        }
        assertEquals(500, SyncTracker.list(null, NOW).size());
        assertTrue(SyncTracker.list("Miner0", NOW).isEmpty());
        assertEquals(5, SyncTracker.alerts(NOW).size());
        assertEquals(5, SyncTracker.alerts(NOW).size());
        assertTrue(SyncTracker.list(null, NOW + Duration.ofHours(24).toMillis()).isEmpty());
    }

    @Test
    public void longFileListIsChunkedWithoutOmittingFiles() {
        var files = new ArrayList<String>();
        for (int i = 0; i < 16; i++) files.add("a".repeat(150) + i + ".jar");
        record(player, "Miner", files, false, false, NOW);
        var details = SyncTracker.list("Miner", NOW).subList(1, files.size() + 1);
        assertEquals(files.size(), details.size());
        assertTrue(details.containsAll(files));
        assertFalse(details.stream().anyMatch(line -> line.length() > 220));
    }
}
