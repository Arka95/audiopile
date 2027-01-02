package com.audiopile.core.stats;

import com.audiopile.core.interfaces.ISqlDatabase;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SQL-backed {@link IPerformanceRecorder} over the {@code performance-stats} database, with the tables
 * {@code job_performance} (one summary row per job) and {@code download_timing} (one row per download attempt).
 * Rows older than {@link #RETENTION} are deleted together with their timing rows when the store is opened and
 * after every finished job. Writes never throw: a failed write is counted in {@link #writeFailures()} and
 * otherwise ignored so stats cannot change a job's outcome. The age of a row is measured with the injected
 * {@link Clock}. This class owns the database it is given and closes it with itself.
 */
public final class PerformanceStatsStore implements IPerformanceRecorder {
    /** Saved database name (a file name for hosts that keep one file per database). */
    public static final String DATABASE_NAME = "performance-stats.sqlite";
    /** How long a job's stats are kept, counted from the job's start time. */
    public static final Duration RETENTION = Duration.ofDays(7);

    private static final int SCHEMA_VERSION = 1;

    private final ISqlDatabase database;
    private final Clock clock;
    private final AtomicInteger writeFailures = new AtomicInteger();

    /** Takes ownership of {@code database}, makes sure its schema is current and purges expired rows. */
    public PerformanceStatsStore(ISqlDatabase database, Clock clock) throws IOException {
        this.database = database;
        this.clock = clock;
        try {
            ensureSchema();
            purgeExpired();
        } catch (IOException | RuntimeException failure) {
            database.close();
            throw failure;
        }
    }

    /**
     * Creates the tables when the database is new or has another schema version; stats are disposable, so an
     * older schema is dropped rather than migrated. Runs in one transaction.
     */
    private void ensureSchema() throws IOException {
        int version = Integer.parseInt(database.query("PRAGMA user_version").get(0).get("user_version"));
        if (version == SCHEMA_VERSION) return;
        database.inTransaction(() -> {
            database.update("DROP TABLE IF EXISTS download_timing");
            database.update("DROP TABLE IF EXISTS job_performance");
            database.update("CREATE TABLE job_performance (job_id TEXT PRIMARY KEY, status TEXT NOT NULL, "
                    + "started_at INTEGER NOT NULL, finished_at INTEGER NOT NULL, total_millis INTEGER NOT NULL, "
                    + "parse_millis_total INTEGER NOT NULL, parse_millis_avg INTEGER NOT NULL, "
                    + "playlists_total INTEGER NOT NULL, playlists_failed INTEGER NOT NULL, "
                    + "download_millis_total INTEGER NOT NULL, tracks_total INTEGER NOT NULL, "
                    + "downloaded INTEGER NOT NULL, reused INTEGER NOT NULL, failed INTEGER NOT NULL, "
                    + "failure_class TEXT NOT NULL, failure_trace TEXT NOT NULL)");
            database.update("CREATE TABLE download_timing (job_id TEXT NOT NULL, sequence INTEGER NOT NULL, "
                    + "outcome TEXT NOT NULL, millis INTEGER NOT NULL, attempts INTEGER NOT NULL, "
                    + "error_code TEXT NOT NULL, PRIMARY KEY (job_id, sequence))");
            database.update("PRAGMA user_version=" + SCHEMA_VERSION);
            return null;
        });
    }

    /** {@inheritDoc} */
    @Override public void jobStarted(String jobId, long startedAtMillis) {
        write(() -> saveJob(JobPerformanceRecord.running(jobId, startedAtMillis)));
    }

    /** {@inheritDoc} */
    @Override public void downloadFinished(String jobId, DownloadTiming timing) {
        write(() -> database.update("INSERT OR REPLACE INTO download_timing (job_id, sequence, outcome, millis, "
                        + "attempts, error_code) VALUES (?, ?, ?, ?, ?, ?)",
                jobId, Integer.toString(timing.sequence()), timing.outcome().name().toLowerCase(java.util.Locale.ROOT),
                Long.toString(timing.millis()), Integer.toString(timing.attempts()), timing.errorCode()));
    }

    /** {@inheritDoc} The purge runs even when saving the summary failed. */
    @Override public void jobFinished(JobPerformanceRecord record) {
        write(() -> saveJob(record));
        write(this::purgeExpired);
    }

    /**
     * {@inheritDoc} Lists the stale ids first and then marks them in one statement; ABANDONED rows get the
     * current time as their finish time.
     */
    @Override public List<String> abandonStale(long startedBeforeMillis) {
        List<String> abandoned = new ArrayList<>();
        write(() -> {
            String cutoff = Long.toString(startedBeforeMillis);
            for (Map<String, String> row : database.query(
                    "SELECT job_id FROM job_performance WHERE status=? AND started_at < ?",
                    JobStatus.RUNNING.name(), cutoff)) {
                abandoned.add(row.get("job_id"));
            }
            database.update("UPDATE job_performance SET status=?, finished_at=? WHERE status=? AND started_at < ?",
                    JobStatus.ABANDONED.name(), Long.toString(clock.millis()), JobStatus.RUNNING.name(), cutoff);
        });
        return abandoned;
    }

    /** Returns the stored summary of the job, if it exists. */
    public Optional<JobPerformanceRecord> find(String jobId) throws IOException {
        List<Map<String, String>> rows = database.query("SELECT * FROM job_performance WHERE job_id=?", jobId);
        if (rows.isEmpty()) return Optional.empty();
        Map<String, String> row = rows.get(0);
        return Optional.of(new JobPerformanceRecord(row.get("job_id"), JobStatus.valueOf(row.get("status")),
                Long.parseLong(row.get("started_at")), Long.parseLong(row.get("finished_at")),
                Long.parseLong(row.get("total_millis")), Long.parseLong(row.get("parse_millis_total")),
                Long.parseLong(row.get("parse_millis_avg")), Integer.parseInt(row.get("playlists_total")),
                Integer.parseInt(row.get("playlists_failed")), Long.parseLong(row.get("download_millis_total")),
                Integer.parseInt(row.get("tracks_total")), Integer.parseInt(row.get("downloaded")),
                Integer.parseInt(row.get("reused")), Integer.parseInt(row.get("failed")),
                new FailureTrace(row.get("failure_class"), row.get("failure_trace"))));
    }

    /** Returns the stored download timings of the job in sequence order. */
    public List<DownloadTiming> timings(String jobId) throws IOException {
        List<DownloadTiming> timings = new ArrayList<>();
        for (Map<String, String> row : database.query("SELECT sequence, outcome, millis, attempts, error_code "
                + "FROM download_timing WHERE job_id=? ORDER BY sequence", jobId)) {
            timings.add(new DownloadTiming(Integer.parseInt(row.get("sequence")),
                    DownloadTiming.Outcome.valueOf(row.get("outcome").toUpperCase(java.util.Locale.ROOT)),
                    Long.parseLong(row.get("millis")), Integer.parseInt(row.get("attempts")),
                    row.get("error_code")));
        }
        return timings;
    }

    /** Returns how many stats writes failed and were ignored, for diagnostics. */
    public int writeFailures() { return writeFailures.get(); }

    /** Closes the owned database. */
    @Override public void close() {
        database.close();
    }

    /** Inserts or replaces the job's summary row. */
    private void saveJob(JobPerformanceRecord record) throws IOException {
        database.update("INSERT OR REPLACE INTO job_performance (job_id, status, started_at, finished_at, "
                        + "total_millis, parse_millis_total, parse_millis_avg, playlists_total, playlists_failed, "
                        + "download_millis_total, tracks_total, downloaded, reused, failed, failure_class, "
                        + "failure_trace) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                record.jobId(), record.status().name(), Long.toString(record.startedAtMillis()),
                Long.toString(record.finishedAtMillis()), Long.toString(record.totalMillis()),
                Long.toString(record.parseMillisTotal()), Long.toString(record.parseMillisAvg()),
                Integer.toString(record.playlistsTotal()), Integer.toString(record.playlistsFailed()),
                Long.toString(record.downloadMillisTotal()), Integer.toString(record.tracksTotal()),
                Integer.toString(record.downloaded()), Integer.toString(record.reused()),
                Integer.toString(record.failed()), record.failure().exceptionClass(), record.failure().text());
    }

    /** Deletes the jobs that started more than {@link #RETENTION} ago together with their timing rows, atomically. */
    private void purgeExpired() throws IOException {
        String cutoff = Long.toString(clock.millis() - RETENTION.toMillis());
        database.inTransaction(() -> {
            database.update("DELETE FROM download_timing WHERE job_id IN "
                    + "(SELECT job_id FROM job_performance WHERE started_at < ?)", cutoff);
            database.update("DELETE FROM job_performance WHERE started_at < ?", cutoff);
            return null;
        });
    }

    /** Runs one best-effort write: an I/O or runtime failure is counted in {@link #writeFailures()} and swallowed. */
    private void write(IWrite write) {
        try {
            write.run();
        } catch (IOException | RuntimeException failure) {
            writeFailures.incrementAndGet();
        }
    }

    /** A database write that may fail with an {@link IOException}. */
    private interface IWrite { void run() throws IOException; }
}
