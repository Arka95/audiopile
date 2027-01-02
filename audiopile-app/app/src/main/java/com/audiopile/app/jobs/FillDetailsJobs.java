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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Queues {@link FillDetailsWorker} jobs. All jobs of the app share one thread, so MusicBrainz is asked by one job at a
 * time, and a playlist is filled in batches, each its own job, with waiting downloads running between them. The batches
 * of a playlist share one {@link ImportJobs#identity}, so Downloads shows them as one row.
 */
public final class FillDetailsJobs {
    public static final String TAG = "audiopile-fill-details";
    /** Marks the batches of a playlist, which Downloads lists; filling a single audio has no row there. */
    public static final String PLAYLIST_TAG = "audiopile-fill-playlist";
    private static final String URI_TAG = "fill-uri:";
    private static final String NAME_TAG = "fill-name:";
    private static final String DONE_TAG = "fill-done:";
    private static final String TOTAL_TAG = "fill-total:";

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
    public static UUID playlist(Context context, String root, String playlistUri, String name) {
        return start(context, root, playlistUri, name, UUID.randomUUID().toString(), System.currentTimeMillis());
    }

    /** Starts a stopped or failed playlist again in the same Downloads row; audio that is complete is passed over. */
    static void retry(Context context, String root, WorkInfo job, long created) {
        start(context, root, tag(job.getTags(), URI_TAG), name(job), ImportJobs.identity(job), created);
    }

    private static UUID start(Context context, String root, String uri, String name, String identity, long created) {
        return enqueueBatch(context, new Data.Builder().putString("root", root).putString("playlist", uri).build(),
                Set.of(URI_TAG + uri, NAME_TAG + name, ImportJobs.JOB_TAG + identity), created);
    }

    /** Whether the job fills a whole playlist. */
    public static boolean isPlaylist(WorkInfo job) {
        return job.getTags().contains(PLAYLIST_TAG);
    }

    /** Returns the name of the playlist being filled. */
    public static String name(WorkInfo job) {
        return tag(job.getTags(), NAME_TAG);
    }

    /** Returns how many audio files are done: the running batch's progress, or where a waiting batch will begin. */
    public static int done(WorkInfo job) {
        return job.getProgress().getInt("done", number(job, DONE_TAG));
    }

    /** Returns how many audio files the playlist has, or 0 before the first batch has read it. */
    public static int total(WorkInfo job) {
        return job.getProgress().getInt("total", number(job, TOTAL_TAG));
    }

    /** Whether a playlist ended before all of its audio was looked up, so that it can be started again. */
    static boolean canRetry(WorkInfo job) {
        return job.getState() == WorkInfo.State.FAILED
                || (job.getState() == WorkInfo.State.SUCCEEDED && job.getOutputData().getBoolean("stopped", false));
    }

    /** Cancels a playlist by its shared identity, because the batch on screen may just have queued the next one. */
    static void cancel(Context context, WorkInfo job) {
        WorkManager.getInstance(context).cancelAllWorkByTag(ImportJobs.JOB_TAG + ImportJobs.identity(job));
    }

    private static int number(WorkInfo job, String prefix) {
        String value = tag(job.getTags(), prefix);
        return value.isEmpty() ? 0 : Integer.parseInt(value);
    }

    /** Returns the rest of the tag that starts with the prefix, or "" when there is none. */
    private static String tag(Set<String> tags, String prefix) {
        for (String tag : tags) if (tag.startsWith(prefix)) return tag.substring(prefix.length());
        return "";
    }

    /**
     * Queues the rest of a playlist of {@code total} audio files from position {@code start}, carrying the counts so
     * far and the tags that name the playlist. It is newer than the batch before it, so Downloads shows this one.
     */
    static UUID next(Context context, Data input, Set<String> tags, int start, int total, EnrichmentReport report) {
        int[] counts = new int[Outcome.values().length];
        report.counts().forEach((outcome, count) -> counts[outcome.ordinal()] = count);
        Set<String> carried = new HashSet<>(Set.of(DONE_TAG + start, TOTAL_TAG + total));
        for (String prefix : List.of(URI_TAG, NAME_TAG, ImportJobs.JOB_TAG)) carried.add(prefix + tag(tags, prefix));
        String created = tag(tags, ImportJobs.CREATED_TAG);
        return enqueueBatch(context, new Data.Builder().putString("root", input.getString("root"))
                .putString("playlist", input.getString("playlist"))
                .putInt("start", start).putIntArray("counts", counts).build(), carried,
                Math.max(System.currentTimeMillis(), created.isEmpty() ? 0 : Long.parseLong(created) + 1));
    }

    /** Queues one batch by itself, so cancelling a playlist leaves other playlists and downloads alone. */
    private static UUID enqueueBatch(Context context, Data input, Set<String> tags, long created) {
        OneTimeWorkRequest.Builder request = new OneTimeWorkRequest.Builder(FillDetailsWorker.class)
                .setInputData(input).addTag(TAG).addTag(PLAYLIST_TAG).addTag(ImportJobs.CREATED_TAG + created);
        tags.forEach(request::addTag);
        OneTimeWorkRequest batch = request.build();
        WorkManager.getInstance(context).enqueue(batch);
        return batch.getId();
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

    /** Adds a single audio behind those already queued; cancelling one also cancels the ones waiting behind it. */
    private static UUID enqueue(Context context, Data input) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(FillDetailsWorker.class)
                .setInputData(input).addTag(TAG).build();
        WorkManager.getInstance(context).enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request);
        return request.getId();
    }
}
