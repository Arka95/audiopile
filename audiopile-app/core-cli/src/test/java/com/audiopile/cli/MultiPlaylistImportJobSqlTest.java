package com.audiopile.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.DeveloperOptions;
import com.audiopile.core.MultiPlaylistJobScenarios;
import com.audiopile.core.MultiPlaylistImportJob;
import com.audiopile.core.interfaces.ISqlDatabase;
import com.audiopile.core.interfaces.IStoreDatabases;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.staging.SqlImportStaging;
import com.audiopile.core.stats.DownloadTiming;
import com.audiopile.core.stats.JobPerformanceRecord;
import com.audiopile.core.stats.JobStatus;
import com.audiopile.core.stats.PerformanceStatsStore;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The multi-playlist scenarios with both developer switches on over real SQLite files, plus what only a
 * database can show: the recorded job stats and download timings, the seven-day expiry, stale-job recovery
 * and the staging rows left (none) after a job.
 */
public class MultiPlaylistImportJobSqlTest extends MultiPlaylistJobScenarios {
    private static final long BASE = 1_700_000_000_000L;
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final String THREE = "https://music.amazon.in/playlists/THREE";

    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Override protected IStoreDatabases databases() { return new JdbcStoreDatabases(folder.getRoot().toPath()); }

    @Override protected DeveloperOptions developer() { return new DeveloperOptions(true, true); }

    @Override protected void assertNoStagedRows() throws Exception {
        try (ISqlDatabase staging = databases().open(SqlImportStaging.DATABASE_NAME)) {
            for (String table : List.of("staged_job", "staged_playlist", "staged_track")) {
                assertEquals(table, "0", staging.query("SELECT COUNT(*) AS n FROM " + table).get(0).get("n"));
            }
        }
    }

    @Test public void aCompletedJobRecordsItsSummaryAndEveryDownloadTiming() throws Exception {
        provide(ONE, "One", A, B);
        provide(TWO, "Two", B, C);

        MultiPlaylistImportJob.Report report = run(ONE, TWO);

        try (PerformanceStatsStore stats = new PerformanceStatsStore(
                databases().open(PerformanceStatsStore.DATABASE_NAME), Clock.systemUTC())) {
            JobPerformanceRecord record = stats.find(report.jobId()).orElseThrow();
            assertEquals(JobStatus.COMPLETED, record.status());
            assertEquals(2, record.playlistsTotal());
            assertEquals(0, record.playlistsFailed());
            assertEquals(3, record.tracksTotal());
            assertEquals(3, record.downloaded());
            assertEquals(1, record.reused());
            assertEquals(0, record.failed());
            assertTrue(record.finishedAtMillis() >= record.startedAtMillis());
            assertTrue(report.totalMillis() <= record.totalMillis());
            assertFalse(record.failure().present());
            List<DownloadTiming> timings = stats.timings(report.jobId());
            assertEquals(3, timings.size());
            assertTrue(timings.stream().allMatch(timing -> timing.outcome() == DownloadTiming.Outcome.DOWNLOADED
                    && timing.attempts() == 1 && timing.errorCode().isEmpty()));
        }
    }

    @Test public void aPartialJobRecordsTheFailedPlaylistAndTheFailedDownloadCode() throws Exception {
        provide(ONE, "One", A, B);
        downloader.failIds.add("b");

        MultiPlaylistImportJob.Report report = run(ONE, MISSING);

        try (PerformanceStatsStore stats = new PerformanceStatsStore(
                databases().open(PerformanceStatsStore.DATABASE_NAME), Clock.systemUTC())) {
            JobPerformanceRecord record = stats.find(report.jobId()).orElseThrow();
            assertEquals(JobStatus.PARTIAL, record.status());
            assertEquals(2, record.playlistsTotal());
            assertEquals(1, record.playlistsFailed());
            assertEquals(1, record.failed());
            List<DownloadTiming> timings = stats.timings(report.jobId());
            assertTrue(timings.stream().anyMatch(timing -> timing.outcome() == DownloadTiming.Outcome.FAILED
                    && timing.errorCode().equals("invalid_input")));
            assertTrue(timings.stream().anyMatch(timing -> timing.outcome() == DownloadTiming.Outcome.DOWNLOADED));
        }
    }

    @Test public void aCancelledJobIsRecordedAsCancelled() throws Exception {
        provide(ONE, "One", A, B);
        downloader.cancelId = "b";

        assertThrows(InterruptedException.class, () -> run(ONE));

        assertEquals(List.of("CANCELLED"), jobStatuses());
    }

    @Test public void aFailedJobStoresTheFullTraceWithMessagesAndCauses() throws Exception {
        provide(ONE, "One", A);
        failOpeningWith(new IllegalStateException("boom", new IOException("disk gone")));

        assertThrows(IllegalStateException.class, () -> run(ONE));

        try (ISqlDatabase stats = databases().open(PerformanceStatsStore.DATABASE_NAME)) {
            Map<String, String> row = stats.query("SELECT status, failure_class, failure_trace FROM job_performance").get(0);
            assertEquals("FAILED", row.get("status"));
            assertEquals("java.lang.IllegalStateException", row.get("failure_class"));
            String trace = row.get("failure_trace");
            assertTrue(trace, trace.contains("java.lang.IllegalStateException: boom"));
            assertTrue(trace, trace.contains("Caused by: java.io.IOException: disk gone"));
            assertTrue(trace, trace.contains("\tat "));
        }
    }

    @Test public void statsOlderThanSevenDaysAreDeletedWithTheirTimingsAndNewerOnesAreKept() throws Exception {
        MutableClock clock = new MutableClock(BASE);
        provide(ONE, "One", A);
        provide(TWO, "Two", B);
        provide(THREE, "Three", C);
        String first = runAt(clock, BASE, ONE);
        String second = runAt(clock, BASE + 5 * DAY, TWO);
        assertEquals(List.of(first, second), jobIds());

        String third = runAt(clock, BASE + 8 * DAY, THREE);

        assertEquals(List.of(second, third), jobIds());
        try (ISqlDatabase stats = databases().open(PerformanceStatsStore.DATABASE_NAME)) {
            assertEquals("0", stats.query("SELECT COUNT(*) AS n FROM download_timing WHERE job_id=?", first)
                    .get(0).get("n"));
            assertEquals("1", stats.query("SELECT COUNT(*) AS n FROM download_timing WHERE job_id=?", second)
                    .get(0).get("n"));
        }
    }

    @Test public void staleRunningJobsBecomeAbandonedAndTheirStagedRowsAreDeleted() throws Exception {
        MutableClock clock = new MutableClock(BASE);
        long dead = BASE - 2 * DAY;
        long alive = BASE - Duration.ofHours(1).toMillis();
        try (PerformanceStatsStore stats = new PerformanceStatsStore(
                databases().open(PerformanceStatsStore.DATABASE_NAME), clock)) {
            stats.jobStarted("dead", dead);
            stats.jobStarted("alive", alive);
        }
        ProviderPlaylist leftover = new ProviderPlaylist("https://p/old", "Old", List.of(A), true, 1);
        try (SqlImportStaging staging = new SqlImportStaging(databases().open(SqlImportStaging.DATABASE_NAME))) {
            staging.begin("dead", dead);
            staging.putPlaylist("dead", 0, leftover, 1);
            staging.begin("alive", alive);
            staging.putPlaylist("alive", 0, leftover, 1);
        }
        provide(ONE, "One", A);

        String current = runAt(clock, BASE, ONE);

        try (ISqlDatabase stats = databases().open(PerformanceStatsStore.DATABASE_NAME);
                ISqlDatabase staging = databases().open(SqlImportStaging.DATABASE_NAME)) {
            assertEquals("ABANDONED", status(stats, "dead"));
            assertEquals("RUNNING", status(stats, "alive"));
            assertEquals("COMPLETED", status(stats, current));
            assertEquals("0", staging.query("SELECT COUNT(*) AS n FROM staged_playlist WHERE job_id='dead'")
                    .get(0).get("n"));
            assertEquals("1", staging.query("SELECT COUNT(*) AS n FROM staged_playlist WHERE job_id='alive'")
                    .get(0).get("n"));
        }
    }

    private String runAt(MutableClock clock, long millis, String url) throws Exception {
        clock.set(millis);
        return job(databases(), developer(), clock, STALE_AFTER)
                .run(List.of(url), () -> {}, progress -> {}, event -> {}).jobId();
    }

    private List<String> jobIds() throws IOException {
        try (ISqlDatabase stats = databases().open(PerformanceStatsStore.DATABASE_NAME)) {
            return stats.query("SELECT job_id FROM job_performance ORDER BY started_at").stream()
                    .map(row -> row.get("job_id")).toList();
        }
    }

    private List<String> jobStatuses() throws IOException {
        try (ISqlDatabase stats = databases().open(PerformanceStatsStore.DATABASE_NAME)) {
            return stats.query("SELECT status FROM job_performance").stream().map(row -> row.get("status")).toList();
        }
    }

    private static String status(ISqlDatabase stats, String jobId) throws IOException {
        return stats.query("SELECT status FROM job_performance WHERE job_id=?", jobId).get(0).get("status");
    }

    /** A clock that only moves when the test sets it. */
    private static final class MutableClock extends Clock {
        private volatile long millis;

        MutableClock(long millis) { this.millis = millis; }

        void set(long millis) { this.millis = millis; }

        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
    }
}
