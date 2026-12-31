package com.audiopile.app.jobs;

import android.content.Context;

import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.core.enrichment.EnrichmentReport;
import com.audiopile.core.enrichment.EnrichmentReport.Outcome;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Queues {@link FillDetailsWorker} jobs. They run one after another, so MusicBrainz is asked by one job at a time. All
 * jobs of the app share one thread, so a playlist is filled in batches, each its own job, and waiting downloads run
 * between them.
 */
public final class FillDetailsJobs {
    public static final String TAG = "audiopile-fill-details";

    private FillDetailsJobs() {}

    /** Queues one audio of the given library and returns the job's ID. */
    public static UUID audio(Context context, String root, String path) {
        return enqueue(context, new Data.Builder().putString("root", root).putString("path", path).build());
    }

    /**
     * Queues an audio that was just downloaded, to add what its provider left out. A cover is added only when the
     * user downloads album art, and a file that is already complete ends without any request.
     */
    public static void downloaded(Context context, String root, String path) {
        enqueue(context, new Data.Builder().putString("root", root).putString("path", path)
                .putBoolean("automatic", true).build());
    }

    /** Queues every audio of a local playlist and returns the job's ID; the playlist is read when the job starts. */
    public static UUID playlist(Context context, String root, String playlistUri) {
        return enqueue(context, new Data.Builder().putString("root", root).putString("playlist", playlistUri).build());
    }

    /**
     * Queues the rest of a playlist from position {@code start}, carrying the counts so far. The input is given anew
     * because WorkManager also passes the output of the job before, whose keys must therefore differ from these.
     */
    static UUID next(Context context, Data input, int start, EnrichmentReport report) {
        int[] counts = new int[Outcome.values().length];
        report.counts().forEach((outcome, count) -> counts[outcome.ordinal()] = count);
        return enqueue(context, new Data.Builder().putString("root", input.getString("root"))
                .putString("playlist", input.getString("playlist"))
                .putInt("start", start).putIntArray("counts", counts).build());
    }

    /** Returns the counts of the batches before this one; empty for a first batch. */
    static Map<Outcome, Integer> earlierCounts(Data input) {
        Map<Outcome, Integer> earlier = new EnumMap<>(Outcome.class);
        int[] counts = input.getIntArray("counts");
        for (Outcome outcome : Outcome.values()) {
            if (counts != null && outcome.ordinal() < counts.length && counts[outcome.ordinal()] > 0) {
                earlier.put(outcome, counts[outcome.ordinal()]);
            }
        }
        return earlier;
    }

    /** Follows a playlist through its finished batches and returns the job that holds, or will hold, its result. */
    public static UUID latest(UUID job, List<WorkInfo> jobs) {
        for (WorkInfo candidate : jobs) {
            String next = candidate.getId().equals(job) ? candidate.getOutputData().getString("next") : null;
            if (next != null) return latest(UUID.fromString(next), jobs);
        }
        return job;
    }

    /** Adds the job behind those already queued; cancelling one also cancels the ones waiting behind it. */
    private static UUID enqueue(Context context, Data input) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(FillDetailsWorker.class)
                .setInputData(input).addTag(TAG).build();
        WorkManager.getInstance(context).enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request);
        return request.getId();
    }
}
