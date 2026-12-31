package com.audiopile.app.jobs;

import android.content.Context;

import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;

import java.util.UUID;

/**
 * Queues {@link FillDetailsWorker} jobs. They run one after another, apart from downloads, so filling details never
 * blocks an import and MusicBrainz is asked by one job at a time.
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

    /** Adds the job behind those already queued; cancelling one also cancels the ones waiting behind it. */
    private static UUID enqueue(Context context, Data input) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(FillDetailsWorker.class)
                .setInputData(input).addTag(TAG).build();
        WorkManager.getInstance(context).enqueueUniqueWork(TAG, ExistingWorkPolicy.APPEND_OR_REPLACE, request);
        return request.getId();
    }
}
