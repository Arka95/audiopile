package com.audiopile.app.jobs;

import android.content.Context;

import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.importing.ImportIds;

/** Queues durable metadata-only refreshes separately from audio import/download jobs. */
public final class PlaylistRefreshJobs {
    public static final String TAG = "audiopile-playlist-refresh";
    private static final String REMOTE_TAG = "remote-refresh";

    private PlaylistRefreshJobs() {}

    /** Capture the selected library and coalesce repeated pulls while its refresh is unfinished.
     * Only remote refreshes require network access; neither request invokes the import worker.
     */
    public static OneTimeWorkRequest enqueue(Context context, String root, boolean remote) {
        var builder = new OneTimeWorkRequest.Builder(PlaylistRefreshWorker.class)
                .setInputData(new Data.Builder().putString("root", root).putBoolean("remote", remote).build())
                .addTag(TAG).addTag(rootTag(root));
        if (remote) {
            builder.addTag(REMOTE_TAG).setConstraints(
                    new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build());
        }
        OneTimeWorkRequest request = builder.build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                rootTag(root) + ":" + remote, ExistingWorkPolicy.KEEP, request);
        return request;
    }

    public static String rootTag(String root) { return "refresh-root:" + ImportIds.hash(root); }
    public static boolean isRemote(WorkInfo work) { return work.getTags().contains(REMOTE_TAG); }
}
