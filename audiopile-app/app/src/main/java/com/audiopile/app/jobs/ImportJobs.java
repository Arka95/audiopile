package com.audiopile.app.jobs;

import android.content.Context;

import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.ImportIds;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.io.IOException;
import java.util.Set;
import java.util.stream.Collectors;

/** Independent durable jobs: cancellation or failure of one playlist never cancels another. */
public final class ImportJobs {
    public static final String TAG = "audiopile-playlist-import";
    private static final String SOURCE_TAG = "playlist:";
    private static final String JOB_TAG = "job:";
    private ImportJobs() {}

    public static void enqueue(Context context, List<Playlist> playlists, boolean retryOnly) {
        List<OneTimeWorkRequest> jobs = new ArrayList<>();
        long created = System.currentTimeMillis();
        for (Playlist playlist : playlists) {
            jobs.add(request(playlist, retryOnly, java.util.UUID.randomUUID().toString(), created++));
        }
        if (!jobs.isEmpty()) WorkManager.getInstance(context).enqueue(jobs);
    }

    /** Refresh each remote source through the ordinary import/download worker.
     * Unique pending refreshes suppress repeated Sync taps while later completed runs remain repeatable.
     */
    public static void sync(Context context, List<Playlist> playlists) {
        WorkManager manager = WorkManager.getInstance(context);
        long created = System.currentTimeMillis();
        for (Playlist playlist : playlists) {
            manager.enqueueUniqueWork("audiopile-sync:" + ImportIds.hash(playlist.url()), ExistingWorkPolicy.KEEP,
                    request(playlist, false, java.util.UUID.randomUUID().toString(), created++));
        }
    }

    /** Read pending source identities off the UI thread with a bounded WorkManager wait.
     * Deletion uses the complete set; individual sync suppresses already active sources.
     */
    public static Set<String> pendingSources(Context context) throws IOException {
        return await(WorkManager.getInstance(context).getWorkInfosByTag(TAG)).stream()
                .filter(job -> !job.getState().isFinished()).map(ImportJobs::source).collect(Collectors.toSet());
    }

    /** Persist an individual sync request before reporting it queued to the UI.
     * The same unique-work name keeps repeated taps from creating duplicate refresh jobs.
     */
    public static void syncAndWait(Context context, Playlist playlist) throws IOException {
        await(WorkManager.getInstance(context).enqueueUniqueWork(
                "audiopile-sync:" + ImportIds.hash(playlist.url()), ExistingWorkPolicy.KEEP,
                request(playlist, false, java.util.UUID.randomUUID().toString(), System.currentTimeMillis()))
                .getResult());
    }

    private static <T> T await(com.google.common.util.concurrent.ListenableFuture<T> result) throws IOException {
        try {
            return result.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("The playlist action was interrupted.", exception);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException exception) {
            throw new IOException("Unable to confirm download queue status.", exception);
        }
    }

    /** Give an eligible failed job a new attempt budget while retaining its visible job identity.
     * Unique work suppresses repeated taps while an attempt is queued or running.
     */
    public static void retry(Context context, WorkInfo job) {
        if (!canRetry(job)) return;
        String identity = identity(job);
        OneTimeWorkRequest attempt = request(new Playlist(source(job)), hasImportedSongs(job), identity,
                Math.max(System.currentTimeMillis(), created(job) + 1));
        WorkManager.getInstance(context).enqueueUniqueWork(
                "audiopile-retry:" + identity, ExistingWorkPolicy.KEEP, attempt);
    }

    public static boolean canRetry(WorkInfo job) {
        return job.getState() == WorkInfo.State.FAILED
                || (job.getState() == WorkInfo.State.SUCCEEDED && job.getOutputData().getInt("failed", 0) > 0);
    }

    public static boolean hasImportedSongs(WorkInfo job) {
        String error = job.getOutputData().getString("error_code");
        if (ImportFailure.Code.SOURCE_FORMAT_CHANGED.value().equals(error)
                || ImportFailure.Code.SOURCE_INCOMPLETE.value().equals(error)) return false;
        String name = job.getOutputData().getString("name");
        return name != null && !name.isBlank() && job.getOutputData().getInt("total", 0) > 0;
    }

    /** Remove only a logical job whose latest attempt has finished.
     * Rechecking current work prevents a stale failed tile from hiding a running retry.
     */
    public static boolean canRemove(List<WorkInfo> work, WorkInfo target) {
        return latestAttempts(work).stream().anyMatch(job -> identity(job).equals(identity(target))
                && job.getState().isFinished());
    }

    /** Filter whole logical histories, retaining active jobs even if an old record was removed.
     * Separate shares of the same playlist remain independent.
     */
    public static List<WorkInfo> visibleAttempts(List<WorkInfo> work, java.util.Set<String> removed) {
        return latestAttempts(work).stream()
                .filter(job -> !job.getState().isFinished() || !removed.contains(identity(job))).toList();
    }

    public static String identity(WorkInfo job) {
        for (String tag : job.getTags()) if (tag.startsWith(JOB_TAG)) return tag.substring(JOB_TAG.length());
        return job.getId().toString();
    }

    /** Show the latest attempt of each logical job without merging independent shares of one URL.
     * Old requests without identity tags use their original WorkManager UUID as the root identity.
     */
    public static List<WorkInfo> latestAttempts(List<WorkInfo> work) {
        java.util.Map<String, WorkInfo> latest = new java.util.LinkedHashMap<>();
        for (WorkInfo job : work) {
            latest.merge(identity(job), job, (previous, next) -> created(next) > created(previous)
                    ? next : previous);
        }
        return new ArrayList<>(latest.values());
    }

    private static OneTimeWorkRequest request(Playlist playlist, boolean retryOnly, String identity, long created) {
        return new OneTimeWorkRequest.Builder(PlaylistImportWorker.class)
                .setInputData(new Data.Builder().putString("url", playlist.url())
                        .putString("playlist_type", playlist.type().name()).putBoolean("retry_only", retryOnly).build())
                .addTag(TAG).addTag(SOURCE_TAG + playlist.url()).addTag(JOB_TAG + identity).addTag("created:" + created)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build();
    }

    public static String source(androidx.work.WorkInfo job) {
        for (String tag : job.getTags()) if (tag.startsWith(SOURCE_TAG)) return tag.substring(SOURCE_TAG.length());
        return "";
    }

    public static Long created(androidx.work.WorkInfo job) {
        for (String tag : job.getTags()) {
            if (tag.startsWith("created:")) {
                try { return Long.parseLong(tag.substring(8)); } catch (NumberFormatException ignored) { return 0L; }
            }
        }
        return 0L;
    }
}
