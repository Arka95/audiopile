package com.audiopile.app.jobs;

import androidx.work.Data;

import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.model.ImportProgress;

/**
 * Builds the WorkManager {@link Data} that the import worker publishes as progress and as final output.
 *
 * <p>Responsible for the stable key names and value ranges the Downloads screen reads ({@code stage}, {@code name},
 * {@code title}, {@code total}, {@code completed}, {@code downloaded}, {@code reused}, {@code failed},
 * {@code attempt}, {@code percent}, {@code parallel_limit}, {@code count_verified}, {@code expected_count},
 * {@code wall_ms}, {@code error_code}). Pure mapping from core's {@link ImportProgress} and
 * {@link ImportWorkflow.Report}; no Android services, so it runs in JVM tests.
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

    /** Truncates text to {@link #MAX_TEXT} characters; the full title stays in the Store, only this display copy is cut. */
    static String bounded(String value) {
        return value.length() > MAX_TEXT ? value.substring(0, MAX_TEXT) : value;
    }
}
