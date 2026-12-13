package com.minezone.auth.early;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** Recent, unconfirmed discrepancies for files managed by the server's update manifest. */
public final class SyncTracker {
    private static final long GRACE = Duration.ofMinutes(10).toMillis();
    private static final long RETENTION = Duration.ofHours(24).toMillis();
    private static final int MAX_PLAYERS = 500;
    private static final int ALERTS_PER_POLL = 5;
    private static final int DETAIL_LINE_LENGTH = 220;
    private record Unverified(String name, long seen, List<String> requested) {}
    private static final LinkedHashMap<UUID, Unverified> unverified = new LinkedHashMap<>();
    private static final LinkedHashMap<UUID, Report> reports = new LinkedHashMap<>();
    private static final LinkedHashMap<UUID, List<String>> previousFiles = new LinkedHashMap<>();
    private static final LinkedHashMap<UUID, Long> lastAlerts = new LinkedHashMap<>();

    private SyncTracker() {}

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
                          long firstSeen, long lastSeen, boolean repeated, Status announced) {
        Status status(long now) {
            if (failed) return Status.FAILED;
            if (repeated) return Status.REPEATED;
            return now - firstSeen >= GRACE ? Status.UNCONFIRMED : Status.PENDING;
        }

        String describe(Status status) {
            String count = files.isEmpty() ? "" : ", неактуальных файлов " + files.size();
            if (files.isEmpty() && !duplicates)
                count = failed ? ", список файлов недоступен" : ", список файлов ещё не получен";
            return name + " — " + status.label + count + (duplicates ? ", есть дубликаты" : "");
        }

        Report announce(Status status) {
            return new Report(name, files, duplicates, failed, firstSeen, lastSeen, repeated, status);
        }
    }

    /** A legacy login proves neither a mismatch nor a successful installation. */
    public static synchronized void withoutReport(UUID id, String name, long now) {
        expire(now);
        var previous = unverified.remove(id);
        unverified.put(id,new Unverified(name,now,previous == null ? List.of() : previous.requested));
        trim(unverified);
    }

    /** Only pass filenames already matched to a server manifest entry. */
    public static synchronized void requested(UUID id, String file, long now) {
        var old = unverified.get(id);
        if (old == null || old.requested.size() >= 512 || old.requested.contains(file)) return;
        var files = new ArrayList<>(old.requested);
        files.add(file);
        unverified.put(id,new Unverified(old.name,now,List.copyOf(files)));
    }

    public static synchronized void begin(UUID id, String name, SyncReport status, long now) {
        boolean duplicates = status == SyncReport.DUPLICATES;
        boolean failed = status == SyncReport.FAILED;
        expire(now);
        Report previous = reports.get(id);
        if (previous != null && previous.lastSeen > now) return;
        unverified.remove(id);
        previousFiles.remove(id);
        if (status == SyncReport.CLEAN) {
            reports.remove(id);
            return;
        }

        boolean same = previous != null && previous.duplicates == duplicates;
        // A second visit with a different set of outdated files may be a new release.
        boolean compareFiles = same && !failed && !previous.files.isEmpty();
        if (compareFiles) previousFiles.put(id,previous.files);
        boolean repeated = same && !compareFiles && (previous.repeated || previous.lastSeen < now && !failed);
        reports.remove(id);
        reports.put(id, new Report(name, List.of(), duplicates, failed,
                same ? previous.firstSeen : now, now, repeated, same ? previous.announced : null));
        trim(reports);
    }

    public static synchronized void details(UUID id, long originalTime, List<String> files) {
        Report r = reports.get(id);
        if (r == null || r.lastSeen != originalTime || r.failed || !r.files.isEmpty()) return;
        var sorted = files.stream().distinct().sorted().toList();
        var previous = previousFiles.remove(id);
        boolean changed = previous != null && !previous.equals(sorted);
        reports.put(id,new Report(r.name,sorted,r.duplicates,false,
                changed ? r.lastSeen : r.firstSeen,r.lastSeen,r.repeated || sorted.equals(previous),
                changed ? null : r.announced));
    }

    /** A later download error only applies to the report from the same attempt. */
    public static synchronized void failed(UUID id, long originalTime, long now) {
        expire(now);
        Report report = reports.get(id);
        if (report == null || report.lastSeen != originalTime || report.failed || now < originalTime) return;
        reports.remove(id);
        reports.put(id, new Report(report.name, report.files, report.duplicates, true,
                report.firstSeen, now, report.repeated, report.announced));
    }

    public static synchronized List<String> alerts(long now) {
        expire(now);
        List<String> alerts = new ArrayList<>();
        for (var entry : reports.entrySet()) {
            if (alerts.size() >= ALERTS_PER_POLL) break;
            UUID id = entry.getKey();
            Report report = entry.getValue();
            Status status = report.status(now);
            boolean escalated = status == Status.FAILED && report.announced != null && report.announced != Status.FAILED;
            if (status == Status.PENDING || (report.announced != null && !escalated)) continue;
            Long last = lastAlerts.get(id);
            if (!escalated && last != null && now - last < GRACE) continue;

            alerts.add(report.describe(status));
            entry.setValue(report.announce(status));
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
            lines.add(client.name + " — нет отчёта клиента, запрошено файлов " + client.requested.size()
                    + " (" + Instant.ofEpochMilli(client.seen) + ")");
            if (nick != null) appendFiles(lines,client.requested);
        }
        return List.copyOf(lines);
    }

    public static synchronized void clear() {
        unverified.clear();
        reports.clear();
        previousFiles.clear();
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
        previousFiles.keySet().retainAll(reports.keySet());
        lastAlerts.values().removeIf(time -> now - time >= GRACE);
    }

    private static void trim(LinkedHashMap<UUID, ?> entries) {
        while (entries.size() > MAX_PLAYERS) entries.pollFirstEntry();
    }
}
