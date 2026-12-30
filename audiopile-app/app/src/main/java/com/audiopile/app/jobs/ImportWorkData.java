package com.audiopile.app.jobs;

import androidx.work.Data;

import com.audiopile.core.MultiPlaylistImportJob;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.importing.MultiPlaylistWorkflow;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.stats.JobStatus;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * Builds the WorkManager {@link Data} that the import worker publishes as progress and as final output.
 *
 * <p>Responsible for the stable key names and value ranges the Downloads screen reads ({@code stage}, {@code name},
 * {@code title}, {@code total}, {@code completed}, {@code downloaded}, {@code reused}, {@code failed},
 * {@code attempt}, {@code percent}, {@code parallel_limit}, {@code count_verified}, {@code expected_count},
 * {@code wall_ms}, {@code error_code}) and, for the all-playlists sync, {@code playlists}, {@code playlists_done} and
 * {@code playlists_failed}. Pure mapping from core's {@link ImportProgress}, {@link ImportWorkflow.Report} and
 * {@link MultiPlaylistImportJob.Report}; no Android services, so it runs in JVM tests.
 */
public final class ImportWorkData {
    /** Longest playlist name or Track title stored, which keeps each Data value well under WorkManager's size limit. */
    static final int MAX_TEXT = 250;
    /** Most failed playlists whose name and code are listed in the final output of a sync. */
    static final int MAX_FAILED_LISTED = 8;

    private ImportWorkData() {}

    /**
     * Starts a Data builder for a stage: the stage name and parallel limit always, plus the counters, playlist name
     * and current Track title from {@code current} when a progress update has been seen (it may be null before that).
     */
    public static Data.Builder stage(String stage, int parallelLimit, ImportProgress current) {
        Data.Builder builder = new Data.Builder().putString("stage", stage).putInt("parallel_limit", parallelLimit);
        if (current != null) {
            builder.putString("name", bounded(current.playlistName())).putString("title", bounded(current.title()))
                    .putInt("total", current.total()).putInt("completed", current.completed())
                    .putInt("downloaded", current.downloaded()).putInt("reused", current.reused())
                    .putInt("failed", current.failed()).putInt("attempt", current.attempt())
                    .putInt("percent", current.percent()).putInt("playlists_done", current.playlistsFinished());
        }
        return builder;
    }

    /** The final stage of a finished run: {@code partial} when any Track failed, otherwise {@code completed}. */
    public static String outcome(ImportWorkflow.Report report) {
        return report.failed() > 0 ? "partial" : "completed";
    }

    /** Adds the verified-count flag, the provider's expected count and the wall time that a successful run reports. */
    public static Data.Builder withReport(Data.Builder builder, ImportWorkflow.Report report) {
        return builder.putBoolean("count_verified", report.countVerified())
                .putInt("expected_count", report.expectedCount()).putLong("wall_ms", report.wallMillis());
    }

    /**
     * Names the playlist a reading update is about: the update carries only the link in its title, so the stage data
     * takes the known {@code name} (possibly empty) and leaves the title empty. Other updates pass through unchanged.
     */
    public static ImportProgress syncProgress(ImportProgress value, String name) {
        if (!"reading_playlist".equals(value.stage())) return value;
        return new ImportProgress(value.stage(), name, value.total(), value.completed(), value.downloaded(),
                value.reused(), value.failed(), "", 0, value.percent(), value.playlistsFinished(),
                value.playlistsTotal());
    }

    /** Like {@link #stage} for the all-playlists sync: also carries how many playlists the job covers ({@code playlists}). */
    public static Data.Builder syncStage(String stage, int parallelLimit, ImportProgress current, int playlists) {
        return stage(stage, parallelLimit, current).putInt("playlists", playlists);
    }

    /** The final stage of an all-playlists sync: {@code partial} when the core job reports PARTIAL, otherwise {@code completed}. */
    public static String syncOutcome(MultiPlaylistImportJob.Report report) {
        return report.status() == JobStatus.PARTIAL ? "partial" : "completed";
    }

    /**
     * Adds the final counters of an all-playlists sync: Track occurrences as {@code total} and {@code completed},
     * the downloaded, reused and failed counts, how many playlists failed ({@code playlists_failed}) and the wall
     * time. The count is marked verified because a sync has no single provider total to compare with.
     */
    public static Data.Builder withSyncReport(Data.Builder builder, MultiPlaylistImportJob.Report report) {
        return withSyncReport(builder, report, Map.of());
    }

    /**
     * Like {@link #withSyncReport(Data.Builder, MultiPlaylistImportJob.Report)} and also lists the playlists that
     * failed as {@code failed_playlists}, one "name · code" line each, at most {@link #MAX_FAILED_LISTED} lines. A
     * playlist whose name the report lacks (it failed before it was read) takes its name from {@code names}, keyed by link.
     */
    public static Data.Builder withSyncReport(Data.Builder builder, MultiPlaylistImportJob.Report report,
            Map<String, String> names) {
        String failures = report.playlists().stream().filter(MultiPlaylistWorkflow.PlaylistOutcome::failed)
                .limit(MAX_FAILED_LISTED).map(outcome -> failureLine(outcome, names))
                .collect(Collectors.joining("\n"));
        return withSyncCounts(builder, report).putString("failed_playlists", failures);
    }

    /** "name · code" for a failed playlist, using the known name, else the one looked up by link, else a generic label. */
    private static String failureLine(MultiPlaylistWorkflow.PlaylistOutcome outcome, Map<String, String> names) {
        String name = outcome.name().isBlank() ? names.getOrDefault(outcome.url(), "") : outcome.name();
        return bounded(name.isBlank() ? "Playlist" : name) + " · " + outcome.failureCode();
    }

    /** The counters shared by every final sync output; see {@link #withSyncReport(Data.Builder, MultiPlaylistImportJob.Report)}. */
    private static Data.Builder withSyncCounts(Data.Builder builder, MultiPlaylistImportJob.Report report) {
        return builder.putInt("total", report.occurrences()).putInt("completed", report.occurrences())
                .putInt("downloaded", report.downloaded()).putInt("reused", report.reused())
                .putInt("failed", report.failed()).putInt("percent", 0)
                .putInt("playlists", report.playlists().size()).putInt("playlists_done", report.playlists().size())
                .putInt("playlists_failed", report.playlistsFailed())
                .putBoolean("count_verified", true).putLong("wall_ms", report.totalMillis());
    }

    /** Truncates text to {@link #MAX_TEXT} characters; the full title stays in the Store, only this display copy is cut. */
    static String bounded(String value) {
        return value.length() > MAX_TEXT ? value.substring(0, MAX_TEXT) : value;
    }
}
