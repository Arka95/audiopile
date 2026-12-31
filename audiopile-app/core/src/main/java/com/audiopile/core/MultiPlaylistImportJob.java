package com.audiopile.core;

import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.MultiPlaylistWorkflow;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportStaging;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.staging.MemoryImportStaging;
import com.audiopile.core.staging.SqlImportStaging;
import com.audiopile.core.stats.FailureTrace;
import com.audiopile.core.stats.IPerformanceRecorder;
import com.audiopile.core.stats.JobPerformanceRecord;
import com.audiopile.core.stats.JobStatus;
import com.audiopile.core.stats.NoPerformanceRecorder;
import com.audiopile.core.stats.PerformanceStatsStore;
import com.audiopile.core.stats.TimingDownloaderFactory;
import com.audiopile.core.store.InvalidStoreException;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Imports several playlist links into a library as one job: it parses every link, stores the playlists and new
 * Tracks, downloads the Audio of each distinct Track once even when playlists share it, and publishes every
 * playlist. It is the multi-link counterpart of {@link PlaylistImportJob} and takes the same {@code Host} and
 * {@code Options}, plus {@link DeveloperOptions} that move the parsed playlists into a staging database and
 * record job performance. This class owns the job lifecycle: the staging, the performance recorder, stale-job
 * recovery and the final status; the stages themselves live in {@code MultiPlaylistWorkflow}.
 */
public final class MultiPlaylistImportJob {
    /** A job still RUNNING after this long is considered dead and is recovered by the next job. */
    static final Duration STALE_AFTER = Duration.ofHours(24);

    /**
     * What a job that ended without throwing achieved. A cancelled or failed job throws instead; its status is
     * recorded in the performance stats when they are on.
     *
     * @param status COMPLETED, or PARTIAL when a playlist failed to parse or store or a Track failed to download
     * @param playlists the outcome of each distinct link in the order given
     * @param tracksTotal distinct Tracks across all playlists
     * @param occurrences Track occurrences across all playlists that were processed
     * @param downloaded occurrences whose Audio was downloaded
     * @param reused occurrences satisfied by existing Audio or by another occurrence of the same Track
     * @param failed occurrences that failed to download
     * @param totalMillis wall time of the whole job
     * @param parseMillisTotal sum of the per-playlist parse times
     * @param downloadMillis sum of the per-playlist download times, which overlap in wall time
     */
    public record Report(String jobId, JobStatus status, List<MultiPlaylistWorkflow.PlaylistOutcome> playlists,
            int tracksTotal, int occurrences, int downloaded, int reused, int failed, long totalMillis,
            long parseMillisTotal, long downloadMillis) {
        public Report { playlists = List.copyOf(playlists); }

        /** Number of links that could not be parsed or stored. */
        public int playlistsFailed() {
            return (int) playlists.stream().filter(MultiPlaylistWorkflow.PlaylistOutcome::failed).count();
        }
    }

    private final PlaylistImportJob.Host host;
    private final PlaylistImportJob.Options options;
    private final DeveloperOptions developer;
    private final RunWiring.IFactory wiring;
    private final Clock clock;
    private final Duration staleAfter;

    /** Creates a job with both developer switches off. */
    public MultiPlaylistImportJob(PlaylistImportJob.Host host, PlaylistImportJob.Options options) {
        this(host, options, DeveloperOptions.OFF);
    }

    /** Creates a job with the given developer switches; no work happens until {@link #run}. */
    public MultiPlaylistImportJob(PlaylistImportJob.Host host, PlaylistImportJob.Options options,
            DeveloperOptions developer) {
        this(host, options, developer, new PlaylistImportJob(host, options)::open, Clock.systemUTC(), STALE_AFTER);
    }

    /** Test seam: supplies the run wiring, the clock used for stats and stale-job recovery, and the staleness threshold. */
    MultiPlaylistImportJob(PlaylistImportJob.Host host, PlaylistImportJob.Options options, DeveloperOptions developer,
            RunWiring.IFactory wiring, Clock clock, Duration staleAfter) {
        this.host = host;
        this.options = options;
        this.developer = developer;
        this.wiring = wiring;
        this.clock = clock;
        this.staleAfter = staleAfter;
    }

    /**
     * Runs the job for {@code urls} (duplicates are ignored) and returns its {@link Report}.
     *
     * <p>The job always ends in exactly one status. It throws, after publishing what was already downloaded,
     * when it is cancelled ({@link InterruptedException} from {@code cancellation}) or fails unexpectedly. The
     * job's staged rows are deleted in every case, and the performance recorder is finalized without ever
     * changing the outcome. A playlist that fails to parse or store does not fail the job; the report is then
     * PARTIAL.
     *
     * @param progress receives progress updates
     * @param metricEvents receives timing events for each measured stage
     * @throws IllegalArgumentException when {@code urls} is empty
     */
    public Report run(List<String> urls, ICancellation cancellation, IProgressListener progress,
            Consumer<ImportMetrics.Event> metricEvents) throws Exception {
        return run(urls, cancellation, progress, new ImportMetrics(UUID.randomUUID().toString(), metricEvents));
    }

    /**
     * Same as {@link #run(List, ICancellation, IProgressListener, Consumer)} but records timings into a
     * caller-owned {@link ImportMetrics}, so the host can take a {@link ImportMetrics#snapshot()} afterwards
     * (also after a failed or cancelled job). The job id is {@code metrics.runId()}.
     */
    public Report run(List<String> urls, ICancellation cancellation, IProgressListener progress,
            ImportMetrics metrics) throws Exception {
        if (urls.isEmpty()) throw new IllegalArgumentException("At least one playlist link is needed.");
        String jobId = metrics.runId();
        long startedAt = clock.millis();
        try (IPerformanceRecorder recorder = openRecorder(); IImportStaging staging = openStaging()) {
            recoverStaleJobs(recorder, staging);
            recorder.jobStarted(jobId, startedAt);
            return runJob(jobId, startedAt, urls, cancellation, progress, metrics, recorder, staging);
        }
    }

    /**
     * Runs one registered job and decides its final status: COMPLETED or PARTIAL when the stages returned,
     * CANCELLED when interrupted, FAILED (with the full trace) otherwise. In {@code finally} the staged rows
     * are deleted and the recorder receives the final record, so neither success, failure nor cancellation
     * leaves rows behind.
     */
    private Report runJob(String jobId, long startedAt, List<String> urls, ICancellation cancellation,
            IProgressListener progress, ImportMetrics metrics, IPerformanceRecorder recorder,
            IImportStaging staging) throws Exception {
        JobStatus status = JobStatus.FAILED;
        FailureTrace trace = FailureTrace.NONE;
        MultiPlaylistWorkflow workflow = null;
        try {
            staging.begin(jobId, startedAt);
            try (RunWiring run = wiring.open(cancellation, metrics)) {
                TimingDownloaderFactory downloaders = new TimingDownloaderFactory(run.downloaders(),
                        timing -> recorder.downloadFinished(jobId, timing),
                        error -> ImportFailure.classify(error).code().value());
                workflow = new MultiPlaylistWorkflow(run.store(), run.importer(), downloaders,
                        options.parallelDownloads(), run.library(), new DownloadRetryHandler(), cancellation,
                        progress, metrics, staging, jobId);
                MultiPlaylistWorkflow.Result result = workflow.run(urls);
                status = result.failed() > 0 || result.playlists().stream()
                        .anyMatch(MultiPlaylistWorkflow.PlaylistOutcome::failed) ? JobStatus.PARTIAL : JobStatus.COMPLETED;
                return report(jobId, status, result, metrics);
            }
        } catch (InterruptedException cancelled) {
            status = JobStatus.CANCELLED;
            throw cancelled;
        } catch (InvalidStoreException invalid) {
            status = JobStatus.FAILED;
            trace = FailureTrace.of(invalid);
            throw PlaylistImportJob.invalidStoreFailure();
        } catch (Exception | Error failure) {
            status = JobStatus.FAILED;
            trace = FailureTrace.of(failure);
            throw failure;
        } finally {
            deleteStaged(staging, jobId);
            recorder.jobFinished(finalRecord(jobId, status, startedAt, metrics, workflow, trace));
        }
    }

    /** Builds the report of a job whose stages returned. */
    private static Report report(String jobId, JobStatus status, MultiPlaylistWorkflow.Result result,
            ImportMetrics metrics) {
        return new Report(jobId, status, result.playlists(), result.tracksTotal(), result.occurrences(),
                result.downloaded(), result.reused(), result.failed(), metrics.wallMillis(),
                result.parseMillisTotal(), result.downloadMillis());
    }

    /**
     * Builds the record the recorder stores at the end: the counters come from the workflow's snapshot (which is
     * valid after a failure too) or are zero when the job failed before the workflow existed.
     */
    private JobPerformanceRecord finalRecord(String jobId, JobStatus status, long startedAt, ImportMetrics metrics,
            MultiPlaylistWorkflow workflow, FailureTrace trace) {
        MultiPlaylistWorkflow.Result result = workflow == null ? null : workflow.snapshot();
        int playlists = result == null ? 0 : result.playlists().size();
        int failedPlaylists = result == null ? 0
                : (int) result.playlists().stream().filter(MultiPlaylistWorkflow.PlaylistOutcome::failed).count();
        long parseTotal = result == null ? 0 : result.parseMillisTotal();
        return new JobPerformanceRecord(jobId, status, startedAt, clock.millis(), metrics.wallMillis(), parseTotal,
                playlists == 0 ? 0 : parseTotal / playlists, playlists, failedPlaylists,
                result == null ? 0 : result.downloadMillis(), result == null ? 0 : result.tracksTotal(),
                result == null ? 0 : result.downloaded(), result == null ? 0 : result.reused(),
                result == null ? 0 : result.failed(), trace);
    }

    /** Opens the stats store when recording is on; if it cannot be opened the job runs without stats rather than failing. */
    private IPerformanceRecorder openRecorder() {
        if (!developer.recordPerformance()) return NoPerformanceRecorder.INSTANCE;
        try {
            return new PerformanceStatsStore(host.databases().open(PerformanceStatsStore.DATABASE_NAME), clock);
        } catch (IOException | RuntimeException unavailable) {
            return NoPerformanceRecorder.INSTANCE;
        }
    }

    /** Opens the SQL staging when database staging is on, otherwise an in-memory staging; a database failure fails the job. */
    private IImportStaging openStaging() throws IOException {
        if (!developer.databaseStaging()) return new MemoryImportStaging();
        return new SqlImportStaging(host.databases().open(SqlImportStaging.DATABASE_NAME));
    }

    /**
     * Recovers jobs of earlier processes that died: stats rows still RUNNING after the threshold become
     * ABANDONED and their staged rows are deleted, and any staged job older than the threshold is deleted even
     * without stats. Does nothing when both developer databases are off. Failures are ignored; recovery is
     * retried by the next job.
     */
    private void recoverStaleJobs(IPerformanceRecorder recorder, IImportStaging staging) {
        if (!developer.databaseStaging() && !developer.recordPerformance()) return;
        long cutoff = clock.millis() - staleAfter.toMillis();
        for (String staleJobId : recorder.abandonStale(cutoff)) deleteStaged(staging, staleJobId);
        try {
            staging.deleteJobsStartedBefore(cutoff);
        } catch (IOException | RuntimeException ignored) {
            // The next job retries the recovery.
        }
    }

    /** Deletes the job's staged rows; a failure is ignored because stale-job recovery removes leftovers later. */
    private static void deleteStaged(IImportStaging staging, String jobId) {
        try {
            staging.deleteJob(jobId);
        } catch (IOException | RuntimeException ignored) {
            // Leftover rows are removed by stale-job recovery.
        }
    }
}
