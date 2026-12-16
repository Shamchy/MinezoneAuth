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

    @Test public void snapshotKeepsNamesAndFilesTogetherAndSortsBothKindsOfReport() {
        record(player, "Miner", List.of("map.jar"), false, false, NOW);
        UUID legacy = UUID.randomUUID();
        SyncTracker.withoutReport(legacy, "Legacy", NOW + 1);
        SyncTracker.requested(legacy, "old-auth.jar", NOW + 2);

        var rows = SyncTracker.snapshot(NOW + 3);
        assertEquals(2, rows.size());
        assertTrue(rows.getFirst().contains("Legacy — нет отчёта клиента"));
        assertTrue(rows.getFirst().contains("old-auth.jar"));
        assertTrue(rows.getLast().startsWith("Miner"));
        assertTrue(rows.getLast().contains("map.jar"));
    }

    @Test public void snapshotBoundsLinesAndSignalsOmittedFiles() {
        record(player, "Builder", List.of("a.jar", "b".repeat(240) + ".jar", "c.jar"), true, false, NOW);

        var row = SyncTracker.snapshot(NOW).getFirst();
        assertTrue(row.length() <= 300);
        assertTrue(row.contains("есть дубликаты"));
        assertTrue(row.contains("a.jar"));
        assertTrue(row.endsWith("… ещё файлов: 2"));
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

    @Test public void showsConsecutiveAttemptsAndResetsWhenFilesChange() {
        record(player, "Miner", List.of("map.jar"), false, false, NOW);
        record(player, "Miner", List.of("map.jar"), false, false, NOW + 100);
        assertTrue(SyncTracker.snapshot(NOW + 100).getFirst().contains("попыток 2"));

        SyncTracker.begin(player, "Miner", SyncReport.UPDATE, NOW + 200);
        assertFalse(SyncTracker.snapshot(NOW + 200).getFirst().contains("повторное расхождение"));
        SyncTracker.details(player, NOW + 100, List.of("old.jar"));
        SyncTracker.details(player, NOW + 200, List.of("map.jar"));
        assertTrue(SyncTracker.snapshot(NOW + 200).getFirst().contains("попыток 3"));
        SyncTracker.failed(player, NOW + 200, NOW + 201);
        var failure = SyncTracker.snapshot(NOW + 201).getFirst();
        assertTrue(failure.contains("сбой проверки или обновления"));
        assertTrue(failure.contains("попыток 3"));

        record(player, "Miner", List.of("tab.jar"), false, false, NOW + 300);
        var changed = SyncTracker.snapshot(NOW + 300).getFirst();
        assertFalse(changed.contains("повторное расхождение"));
        assertFalse(changed.contains("попыток"));
        record(player, "Miner", List.of("tab.jar"), false, false, NOW + 400);
        assertTrue(SyncTracker.snapshot(NOW + 400).getFirst().contains("попыток 2"));
        record(player, "Miner", List.of("tab.jar"), true, false, NOW + 500);
        assertFalse(SyncTracker.snapshot(NOW + 500).getFirst().contains("попыток"));

        long later = NOW + 500 + Duration.ofHours(24).toMillis();
        record(player, "Miner", List.of("tab.jar"), true, false, later);
        assertFalse(SyncTracker.snapshot(later).getFirst().contains("попыток"));
    }

    @Test public void oneLegacyDownloadDoesNotWarnWhenPlayerTakesABreak() {
        SyncTracker.downloaded(player, "Legacy", NOW, List.of("auth.jar"));
        assertTrue(SyncTracker.alerts(NOW + GRACE).isEmpty());
        assertTrue(SyncTracker.snapshot(NOW + GRACE).getFirst().contains("не подтверждено"));
        SyncTracker.downloaded(player, "Legacy", NOW + GRACE + 1, List.of("auth.jar"));
        assertTrue(SyncTracker.alerts(NOW + GRACE + 1).getFirst().contains("попыток 2"));
    }

    @Test public void repeatedLegacyTransfersUseTheSameReportAndResolveOnCleanLogin() {
        SyncTracker.downloaded(player, "Legacy", NOW, List.of("auth.jar", "map.jar"));
        assertTrue(SyncTracker.snapshot(NOW).getFirst().contains("выдача файлов без подтверждения"));
        assertTrue(SyncTracker.alerts(NOW).isEmpty());

        SyncTracker.downloaded(player, "Legacy", NOW, List.of("map.jar", "auth.jar"));
        assertFalse(SyncTracker.snapshot(NOW).getFirst().contains("попыток"));

        SyncTracker.downloaded(player, "Legacy", NOW + 100, List.of("config.jar"));
        assertFalse(SyncTracker.snapshot(NOW + 100).getFirst().contains("попыток"));
        SyncTracker.downloaded(player, "Legacy", NOW + 100, NOW + 101, List.of("map.jar"));
        var alert = SyncTracker.alerts(NOW + 101).getFirst();
        assertTrue(alert.contains("повторное расхождение"));
        assertTrue(alert.contains("попыток 2"));
        assertTrue(alert.contains("выдача файлов без подтверждения"));
        SyncTracker.downloaded(player, "Legacy", NOW + 100, NOW + 102, List.of("auth.jar"));
        SyncTracker.withoutReport(player, "Legacy", NOW + 110);
        var rows = SyncTracker.snapshot(NOW + 110);
        assertEquals(1, rows.size());
        assertTrue(rows.getFirst().contains("попыток 2"));
        assertTrue(rows.getFirst().contains("config.jar"));
        assertTrue(rows.getFirst().contains("auth.jar"));
        assertTrue(SyncTracker.alerts(NOW + 110).isEmpty());

        SyncTracker.downloaded(player, "Legacy", NOW + 200, List.of("auth-new.jar"));
        assertFalse(SyncTracker.snapshot(NOW + 200).getFirst().contains("попыток"));
        SyncTracker.begin(player, "Legacy", SyncReport.CLEAN, NOW + 300);
        SyncTracker.downloaded(player, "Legacy", NOW + 250, NOW + 350, List.of("auth-new.jar"));
        assertTrue(SyncTracker.snapshot(NOW + 350).isEmpty());
    }

    @Test public void secondExplicitFailureCarriesItsAttemptCount() {
        SyncTracker.begin(player, "Miner", SyncReport.FAILED, NOW);
        SyncTracker.begin(player, "Miner", SyncReport.FAILED, NOW + 100);
        assertTrue(SyncTracker.snapshot(NOW + 100).getFirst().contains("попыток 2"));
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
