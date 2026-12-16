package com.minezone.auth.early;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Recent, unconfirmed discrepancies for files managed by the server's update manifest. */
public final class SyncTracker {
    private static final long GRACE = Duration.ofMinutes(10).toMillis();
    private static final long RETENTION = Duration.ofHours(24).toMillis();
    private static final int MAX_PLAYERS = 500;
    private static final int ALERTS_PER_POLL = 5;
    private static final int DETAIL_LINE_LENGTH = 220;
    private static final int SNAPSHOT_LINE_LENGTH = 300;
    private static final int TRUNCATION_NOTICE_BUDGET = 35;
    private record SnapshotRow(long seen, String summary, List<String> files) {}
    private record Unverified(String name, long attempted, long seen, List<String> requested) {}
    private static final LinkedHashMap<UUID, Unverified> unverified = new LinkedHashMap<>();
    private static final LinkedHashMap<UUID, Report> reports = new LinkedHashMap<>();
    // Late transfers can finish after a clean login. Keep that resolution until their tickets expire.
    private static final LinkedHashMap<UUID, Long> lastClean = new LinkedHashMap<>();
    private static final LinkedHashMap<UUID, Long> lastAlerts = new LinkedHashMap<>();

    private static SyncHistory history;

    private SyncTracker() {}

    public static void start(Path db) throws IOException {
        start(db, System::currentTimeMillis);
    }

    static synchronized void start(Path db, LongSupplier clock) throws IOException {
        if (history != null) throw new IllegalStateException("MineZone update history is already running");
        var now = clock.getAsLong();
        SyncHistory store = null;
        try {
            store = new SyncHistory(db, clock);
            var active = store.active(now - RETENTION, MAX_PLAYERS);
            clear();
            for (var attempt : active) {
                var key = attempt.key();
                if (key.state() == SyncHistory.State.UNVERIFIED) {
                    unverified.put(key.player(), new Unverified(attempt.name(), key.attempt(), attempt.seen(), attempt.files()));
                } else {
                    Status announced = attempt.announced() == null ? null : Status.valueOf(attempt.announced());
                    reports.put(key.player(), new Report(attempt.name(), attempt.files(), attempt.duplicates(),
                            attempt.failed(), attempt.firstSeen(), key.attempt(), attempt.seen(), attempt.repeated(),
                            announced, attempt.attempts(), attempt.downloaded(), attempt.comparisonFiles()));
                    if (announced != null) lastAlerts.put(key.player(), attempt.seen());
                }
            }
            store.start();
            history = store;
        } catch (SQLException | RuntimeException error) {
            if (store != null) store.close();
            clear();
            throw new IOException("Cannot load MineZone update history", error);
        }
    }

    public static void stop() {
        SyncHistory store;
        synchronized (SyncTracker.class) {
            store = history;
            history = null;
        }
        if (store != null) store.close();
    }

    private enum Status {
        PENDING("обновление требуется"),
        UNCONFIRMED("обновление не подтверждено"),
        REPEATED("повторное расхождение"),
        FAILED("сбой проверки или обновления");

        private final String label;

        Status(String label) {
            this.label = label;
        }
    }

    private record Report(String name, List<String> files, boolean duplicates, boolean failed,
                          long firstSeen, long attempted, long lastSeen, boolean repeated, Status announced,
                          int attempts, boolean downloaded, List<String> comparisonFiles) {
        Status status(long now) {
            if (failed) return Status.FAILED;
            if (repeated) return Status.REPEATED;
            return now - firstSeen >= GRACE ? Status.UNCONFIRMED : Status.PENDING;
        }

        String describe(Status status) {
            String count = files.isEmpty() ? "" : ", неактуальных файлов " + files.size();
            if (files.isEmpty() && !duplicates)
                count = failed ? ", список файлов недоступен" : ", список файлов ещё не получен";
            String observation = downloaded ? ", выдано файлов " + files.size() + ", выдача файлов без подтверждения" : count;
            String streak = attempts > 1 && (status == Status.REPEATED || status == Status.FAILED)
                    ? ", попыток " + attempts : "";
            return name + " — " + status.label + observation + (duplicates ? ", есть дубликаты" : "") + streak;
        }

        Report announce(Status status) {
            return new Report(name, files, duplicates, failed, firstSeen, attempted, lastSeen, repeated, status, attempts, downloaded, comparisonFiles);
        }
    }

    /** A legacy login proves neither a mismatch nor a successful installation. */
    public static synchronized void withoutReport(UUID id, String name, long now) {
        expire(now);
        var previous = reports.get(id);
        if (previous != null && previous.downloaded) return;
        unverified.remove(id);
        var report = new Unverified(name, now, now, List.of());
        unverified.put(id, report);
        record(id, report);
        trim(unverified);
    }

    /** Only pass filenames already matched to a server manifest entry. */
    public static synchronized void requested(UUID id, String file, long now) {
        var old = unverified.get(id);
        if (old == null || old.requested.size() >= 512 || old.requested.contains(file)) return;
        var files = new ArrayList<>(old.requested);
        files.add(file);
        var report = new Unverified(old.name, old.attempted, now, List.copyOf(files));
        unverified.put(id, report);
        record(id, report);
    }

    public static synchronized void begin(UUID id, String name, SyncReport status, long now) {
        boolean duplicates = status == SyncReport.DUPLICATES;
        boolean failed = status == SyncReport.FAILED;
        expire(now);
        Report previous = reports.get(id);
        if ((previous != null && previous.attempted > now) || resolvedAfter(id, now)) return;
        if (status == SyncReport.CLEAN) {
            unverified.remove(id);
            reports.remove(id);
            lastClean.remove(id);
            lastClean.put(id, now);
            trim(lastClean);
            if (history != null) {
                var key = new SyncHistory.Key(id, now, SyncHistory.State.CLEAN);
                history.record(new SyncHistory.Attempt(key, name, now, now, List.of(), false, false, false, null,
                                1, false, List.of()),
                        name + " — обновление подтверждено (" + Instant.ofEpochMilli(now) + ")");
            }
            return;
        }
        if (previous != null && previous.attempted == now) return;

        boolean same = previous != null && !previous.downloaded && previous.duplicates == duplicates;
        // Delay matching known filenames until trusted details for the new attempt arrive.
        var comparison = same ? knownFiles(previous) : List.<String>of();
        boolean repeated = same && !failed && comparison.isEmpty();
        save(id, new Report(name, List.of(), duplicates, failed, same ? previous.firstSeen : now, now, now,
                repeated, same ? previous.announced : null, same ? previous.attempts + 1 : 1, false, comparison));
    }

    /** Records a completed batch of legacy file transfers. This does not confirm installation. */
    public static synchronized void downloaded(UUID id, String name, long attempt, List<String> files) {
        downloaded(id, name, attempt, attempt, files);
    }

    public static synchronized void downloaded(UUID id, String name, long attempt, long now, List<String> files) {
        if (files.isEmpty() || files.size() > 512 || attempt > now || now - attempt >= RETENTION) return;
        expire(now);
        var previous = reports.get(id);
        var unknown = unverified.get(id);
        if (resolvedAfter(id, attempt) || (previous != null && previous.attempted > attempt)
                || (unknown != null && unknown.attempted > attempt)) return;

        boolean sameTicket = previous != null && previous.attempted == attempt;
        if (sameTicket && !previous.downloaded) return;
        var combined = new java.util.TreeSet<>(files);
        if (sameTicket) {
            combined.addAll(previous.files);
            if (combined.size() == previous.files.size() || combined.size() > 512) return;
        }

        // A legacy ticket may fetch several files independently. Grow its set without
        // counting more attempts. Overlap with the last distinct ticket identifies a retry.
        List<String> baseline = List.of();
        int attempts = 1;
        if (previous != null && previous.downloaded) {
            baseline = sameTicket ? previous.comparisonFiles : previous.files;
            attempts = sameTicket ? previous.attempts : (previous.repeated ? previous.attempts : 1) + 1;
        }
        boolean repeated = baseline.stream().anyMatch(combined::contains);
        long first = sameTicket || repeated ? previous.firstSeen : now;
        Status announced = sameTicket || repeated ? previous.announced : null;
        save(id, new Report(name, List.copyOf(combined), false, false, first, attempt, now, repeated,
                announced, attempts, true, baseline));
    }

    private static boolean resolvedAfter(UUID id, long attempt) {
        Long clean = lastClean.get(id);
        return clean != null && clean >= attempt;
    }

    private static List<String> knownFiles(Report report) {
        return report.files.isEmpty() ? report.comparisonFiles : report.files;
    }

    private static void save(UUID id, Report report) {
        unverified.remove(id);
        reports.remove(id);
        reports.put(id, report);
        record(id, report);
        trim(reports);
    }

    public static synchronized void details(UUID id, long originalTime, List<String> files) {
        Report r = reports.get(id);
        if (r == null || r.lastSeen != originalTime || r.failed || r.downloaded || !r.files.isEmpty()) return;
        var sorted = files.stream().distinct().sorted().toList();
        boolean changed = !r.comparisonFiles.isEmpty() && !r.comparisonFiles.equals(sorted);
        int attempts = changed ? 1 : r.attempts;
        var report = new Report(r.name, sorted, r.duplicates, false, changed ? r.lastSeen : r.firstSeen,
                r.attempted, r.lastSeen, attempts > 1, changed ? null : r.announced, attempts, false, List.of());
        reports.put(id, report);
        record(id, report);
    }

    /** A later download error only applies to the report from the same attempt. */
    public static synchronized void failed(UUID id, long originalTime, long now) {
        expire(now);
        Report report = reports.get(id);
        if (report == null || report.downloaded || report.lastSeen != originalTime || report.failed || now < originalTime) return;
        reports.remove(id);
        var failure = new Report(report.name, report.files, report.duplicates, true,
                report.firstSeen, report.attempted, now, report.repeated, report.announced,
                report.attempts, report.downloaded, report.comparisonFiles);
        reports.put(id, failure);
        record(id, failure);
    }

    public static synchronized List<String> alerts(long now) {
        expire(now);
        List<String> alerts = new ArrayList<>();
        for (var entry : reports.entrySet()) {
            if (alerts.size() >= ALERTS_PER_POLL) break;
            UUID id = entry.getKey();
            Report report = entry.getValue();
            Status status = report.status(now);
            if (report.downloaded && !report.repeated) continue;
            boolean escalated = report.announced != null && status.ordinal() > report.announced.ordinal();
            if (status == Status.PENDING || (report.announced != null && !escalated)) continue;
            Long last = lastAlerts.get(id);
            if (!escalated && last != null && now - last < GRACE) continue;

            alerts.add(report.describe(status));
            var announced = report.announce(status);
            entry.setValue(announced);
            record(id, announced);
            lastAlerts.remove(id);
            lastAlerts.put(id, now);
            trim(lastAlerts);
        }
        return List.copyOf(alerts);
    }

    public static synchronized List<String> list(String nick, long now) {
        expire(now);
        List<String> lines = new ArrayList<>();
        var recent = new ArrayList<>(reports.values());
        for (Report report : recent.reversed()) {
            if (nick != null && !report.name.equalsIgnoreCase(nick)) continue;
            lines.add(report.describe(report.status(now)) + " (" + Instant.ofEpochMilli(report.lastSeen) + ")");
            if (nick != null) appendFiles(lines, report.files);
        }
        for (var entry : unverified.reversed().entrySet()) {
            var client = entry.getValue();
            if (nick != null && !client.name.equalsIgnoreCase(nick)) continue;
            lines.add(describe(client));
            if (nick != null) appendFiles(lines,client.requested);
        }
        return List.copyOf(lines);
    }

    /** Active reports first, followed by the recent history of resolved or previous attempts. */
    public static synchronized List<String> snapshot(long now) {
        expire(now);
        var rows = new ArrayList<SnapshotRow>(reports.size() + unverified.size());
        reports.values().forEach(report -> rows.add(summary(report, now)));
        unverified.values().forEach(client -> rows.add(summary(client)));
        rows.sort(Comparator.comparingLong(SnapshotRow::seen).reversed());
        var lines = new ArrayList<>(rows.stream().map(SyncTracker::snapshotLine).toList());
        if (history != null) {
            var active = new HashSet<SyncHistory.Key>();
            reports.forEach((id, report) -> active.add(reportKey(id, report)));
            unverified.forEach((id, client) -> active.add(unverifiedKey(id, client)));
            int count = 0;
            for (var preview : history.previews()) {
                if (active.contains(preview.key())) continue;
                if (count++ == SyncHistory.VISIBLE_HISTORY) {
                    lines.add("История • показаны 300 последних записей");
                    break;
                }
                lines.add(bounded("История • " + preview.summary()));
            }
        }
        return List.copyOf(lines);
    }

    private static SyncHistory.Key reportKey(UUID id, Report report) {
        return new SyncHistory.Key(id, report.attempted, SyncHistory.State.REPORT);
    }

    private static SyncHistory.Key unverifiedKey(UUID id, Unverified client) {
        return new SyncHistory.Key(id, client.attempted, SyncHistory.State.UNVERIFIED);
    }

    private static void record(UUID id, Unverified client) {
        if (history == null) return;
        history.record(new SyncHistory.Attempt(unverifiedKey(id, client), client.name, client.attempted, client.seen,
                client.requested, false, false, false, null, 1, false, List.of()), snapshotLine(summary(client)));
    }

    private static void record(UUID id, Report report) {
        if (history == null) return;
        history.record(new SyncHistory.Attempt(reportKey(id, report), report.name, report.firstSeen, report.lastSeen,
                report.files, report.duplicates, report.failed, report.repeated,
                report.announced == null ? null : report.announced.name(), report.attempts, report.downloaded,
                report.comparisonFiles), snapshotLine(summary(report, report.lastSeen)));
    }

    private static SnapshotRow summary(Report report, long now) {
        return new SnapshotRow(report.lastSeen, report.describe(report.status(now))
                + " (" + Instant.ofEpochMilli(report.lastSeen) + ")", report.files);
    }

    private static SnapshotRow summary(Unverified client) {
        return new SnapshotRow(client.seen, describe(client), client.requested);
    }

    private static String describe(Unverified client) {
        return client.name + " — нет отчёта клиента, запрошено файлов " + client.requested.size()
                + " (" + Instant.ofEpochMilli(client.seen) + ")";
    }

    private static String snapshotLine(SnapshotRow row) {
        var line = new StringBuilder(row.summary);
        for (int i = 0; i < row.files.size(); i++) {
            String separator = i == 0 ? " • " : ", ";
            String file = row.files.get(i);
            int budget = SNAPSHOT_LINE_LENGTH - (i == row.files.size() - 1 ? 0 : TRUNCATION_NOTICE_BUDGET);
            if (line.length() + separator.length() + file.length() > budget) {
                line.append(" … ещё файлов: ").append(row.files.size() - i);
                break;
            }
            line.append(separator).append(file);
        }
        return bounded(line.toString());
    }

    private static String bounded(String line) {
        if (line.length() <= SNAPSHOT_LINE_LENGTH) return line;
        int end = SNAPSHOT_LINE_LENGTH - 1;
        if (Character.isHighSurrogate(line.charAt(end - 1))) end--;
        return line.substring(0, end) + "…";
    }

    public static synchronized void clear() {
        unverified.clear();
        reports.clear();
        lastClean.clear();
        lastAlerts.clear();
    }

    private static void appendFiles(List<String> lines, List<String> files) {
        var line = new StringBuilder();
        for (String file : files) {
            if (!line.isEmpty() && line.length() + 2 + file.length() > DETAIL_LINE_LENGTH) {
                lines.add(line.toString());
                line.setLength(0);
            }
            if (!line.isEmpty()) line.append(", ");
            line.append(file);
        }
        if (!line.isEmpty()) lines.add(line.toString());
    }

    private static void expire(long now) {
        unverified.values().removeIf(client -> now - client.seen >= RETENTION);
        reports.values().removeIf(report -> now - report.lastSeen >= RETENTION);
        lastClean.values().removeIf(time -> now - time >= RETENTION);
        lastAlerts.values().removeIf(time -> now - time >= GRACE);
    }

    private static void trim(LinkedHashMap<UUID, ?> entries) {
        while (entries.size() > MAX_PLAYERS) entries.pollFirstEntry();
    }
}
