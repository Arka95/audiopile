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
import com.audiopile.app.importing.Playlist;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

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

    /** Give an eligible failed job a new attempt budget while retaining its visible job identity.
     * Unique work suppresses repeated taps while an attempt is queued or running.
     */
    public static void retry(Context context, WorkInfo job, boolean failedOnly) {
        if (!canRetry(job)) return;
        String identity = identity(job);
        OneTimeWorkRequest attempt = request(new Playlist(source(job)), failedOnly, identity,
                Math.max(System.currentTimeMillis(), created(job) + 1));
        WorkManager.getInstance(context).enqueueUniqueWork(
                "audiopile-retry:" + identity, ExistingWorkPolicy.KEEP, attempt);
    }

    public static boolean canRetry(WorkInfo job) {
        return job.getState() == WorkInfo.State.FAILED
                || (job.getState() == WorkInfo.State.SUCCEEDED && job.getOutputData().getInt("failed", 0) > 0);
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
