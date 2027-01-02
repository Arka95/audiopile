package com.audiopile.app.jobs;

import android.content.Context;

import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.core.model.StableIds;

import java.util.UUID;

/**
 * Queues durable refreshes, which never download audio, separately from the import jobs. A refresh of the remote
 * playlists has its own row in Downloads, because it reads every playlist from its provider; a local one has none.
 */
public final class PlaylistRefreshJobs {
    public static final String TAG = "audiopile-playlist-refresh";
    /** Marks a refresh of the remote playlists, which Downloads lists. */
    static final String REMOTE_TAG = "remote-refresh";
    private static final String SINCE_TAG = "since:";

    private PlaylistRefreshJobs() {}

    /** Capture the selected library and coalesce repeated pulls while its refresh is unfinished.
     * Only remote refreshes require network access; neither request invokes the import worker.
     */
    public static OneTimeWorkRequest enqueue(Context context, String root, boolean remote) {
        long now = System.currentTimeMillis();
        return enqueue(context, root, remote, UUID.randomUUID().toString(), now, now);
    }

    /** Reads the remote playlists that {@code job} did not update, in the same Downloads row, unless one is unfinished. */
    static void retry(Context context, String root, WorkInfo job, long created) {
        enqueue(context, root, true, ImportJobs.identity(job), created, since(job));
    }

    /** When the refresh was first asked for; a retry keeps it, so playlists updated since are not read again. */
    static long since(WorkInfo job) {
        for (String tag : job.getTags()) {
            if (tag.startsWith(SINCE_TAG)) return Long.parseLong(tag.substring(SINCE_TAG.length()));
        }
        return Long.MAX_VALUE;
    }

    private static OneTimeWorkRequest enqueue(Context context, String root, boolean remote, String identity,
            long created, long since) {
        var builder = new OneTimeWorkRequest.Builder(PlaylistRefreshWorker.class)
                .setInputData(new Data.Builder().putString("root", root).putBoolean("remote", remote)
                        .putLong("since", since).build())
                .addTag(TAG).addTag(rootTag(root));
        if (remote) {
            builder.addTag(REMOTE_TAG).addTag(ImportJobs.JOB_TAG + identity)
                    .addTag(ImportJobs.CREATED_TAG + created).addTag(SINCE_TAG + since).setConstraints(
                    new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build());
        }
        OneTimeWorkRequest request = builder.build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                rootTag(root) + ":" + remote, ExistingWorkPolicy.KEEP, request);
        return request;
    }

    public static String rootTag(String root) { return "refresh-root:" + StableIds.hash(root); }

    /** Whether the job refreshes the remote playlists rather than the files on the phone. */
    public static boolean isRemote(WorkInfo work) { return work.getTags().contains(REMOTE_TAG); }
}
