package com.audiopile.app.jobs;

import androidx.work.Data;

import com.audiopile.core.MultiPlaylistImportJob;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.stats.JobStatus;

/**
 * Builds the WorkManager {@link Data} that the import worker publishes as progress and as final output.
 *
 * <p>Responsible for the stable key names and value ranges the Downloads screen reads ({@code stage}, {@code name},
 * {@code title}, {@code total}, {@code completed}, {@code downloaded}, {@code reused}, {@code failed},
 * {@code attempt}, {@code percent}, {@code parallel_limit}, {@code count_verified}, {@code expected_count},
 * {@code wall_ms}, {@code error_code}) and, for the all-playlists sync, {@code playlists} and
 * {@code playlists_failed}. Pure mapping from core's {@link ImportProgress}, {@link ImportWorkflow.Report} and
 * {@link MultiPlaylistImportJob.Report}; no Android services, so it runs in JVM tests.
 */
public final class ImportWorkData {
    /** Longest playlist name or Track title stored, which keeps each Data value well under WorkManager's size limit. */
    static final int MAX_TEXT = 250;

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
                    .putInt("percent", current.percent());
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
     * Maps one progress update of the all-playlists sync to what the Downloads tab shows: while links are being read
     * the update counts links, not Tracks, so the Track total is cleared (the bar stays indeterminate) and the link
     * being read is not shown as a Track title; later stages pass through unchanged.
     */
    public static ImportProgress syncProgress(ImportProgress value) {
        if (!"reading_playlist".equals(value.stage())) return value;
        return new ImportProgress(value.stage(), "", 0, 0, 0, 0, 0, "", 0, 0);
    }

    /**
     * Adds which playlist an all-playlists sync is reading: its 1-based place ({@code reading_position}) among the
     * links of the job ({@code reading_total}) and its name, which replaces the empty name of the stage data. The
     * name may be empty when it is not known yet.
     */
    public static Data.Builder withReading(Data.Builder builder, String name, int position, int total) {
        return builder.putString("name", bounded(name)).putInt("reading_position", position)
                .putInt("reading_total", total);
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
        return builder.putInt("total", report.occurrences()).putInt("completed", report.occurrences())
                .putInt("downloaded", report.downloaded()).putInt("reused", report.reused())
                .putInt("failed", report.failed()).putInt("percent", 0)
                .putInt("playlists", report.playlists().size()).putInt("playlists_failed", report.playlistsFailed())
                .putBoolean("count_verified", true).putLong("wall_ms", report.totalMillis());
    }

    /** Truncates text to {@link #MAX_TEXT} characters; the full title stays in the Store, only this display copy is cut. */
    static String bounded(String value) {
        return value.length() > MAX_TEXT ? value.substring(0, MAX_TEXT) : value;
    }
}
