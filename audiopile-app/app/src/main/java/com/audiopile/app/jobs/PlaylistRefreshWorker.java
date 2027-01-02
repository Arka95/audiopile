package com.audiopile.app.jobs;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.ListenableWorker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.host.AndroidImportHost;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.RemoteStoreRefresh;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListenableFutureTask;

import java.util.concurrent.TimeUnit;

/**
 * Refreshes local folders or remote playlist metadata in WorkManager without downloading or publishing Audio.
 *
 * <p>The local branch re-reads the library index; the remote branch delegates to core's
 * {@link PlaylistImportJob#refreshRemote}. It runs on its own thread, because the other jobs share one and would
 * wait for the slowest provider. The local branch holds the library configuration lock; the remote branch takes it only
 * to read or save playlists, and stops if the user chooses another library meanwhile. Both stop through
 * {@link #isStopped()}; the result's {@code message} output is the text the Playlists and Downloads screens show. The
 * remote branch also reports the playlist being read, for its row in Downloads.
 */
public final class PlaylistRefreshWorker extends ListenableWorker {
    public PlaylistRefreshWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    /** Starts the refresh on its own thread and returns its future result. */
    @NonNull @Override public ListenableFuture<Result> startWork() {
        ListenableFutureTask<Result> refresh = ListenableFutureTask.create(this::refresh);
        new Thread(refresh, "playlist-refresh").start();
        return refresh;
    }

    /** Runs the requested refresh if the library is still the one it was asked for; problems become a message. */
    private Result refresh() {
        var app = (AudiopileApplication) getApplicationContext();
        ImportMetrics metrics = new ImportMetrics(getId().toString(),
                event -> android.util.Log.d("AudiopileMetrics", event.toString()));
        try {
            return metrics.measure("playlist_refresh", () -> getInputData().getBoolean("remote", false)
                    ? refreshRemote(app, metrics) : refreshLocal(app));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return failure(requestedRoot(app) == null
                    ? R.string.refresh_library_changed : R.string.refresh_cancelled);
        } catch (Exception failure) {
            android.util.Log.w("AudiopileRefresh", "Refresh failed: " + failure.getClass().getSimpleName());
            return failure(R.string.playlist_refresh_failed);
        }
    }

    /** Re-reads local playlists and the music index while holding the library lock; waiting for it can be cancelled. */
    private Result refreshLocal(AudiopileApplication app) throws Exception {
        var lock = app.getLibraryConfigurationLock();
        do checkCancelled(); while (!lock.tryLock(250, TimeUnit.MILLISECONDS));
        try {
            if (requestedRoot(app) == null) return failure(R.string.refresh_library_changed);
            app.getPlaylistRepository().loadPlaylistSummaries();
            app.getPlaylistRepository().loadLibraryTracks();
            long generation = app.getPlaylistRepository().getLibraryIndexGeneration();
            androidx.core.content.ContextCompat.getMainExecutor(app).execute(
                    () -> app.getTrackCoverArt().updateLibraryGeneration(generation));
            checkCancelled();
            return success(app.getString(R.string.local_playlists_refreshed));
        } finally {
            lock.unlock();
        }
    }

    /** Returns the selected library, or null when it is no longer the one this refresh was asked for. */
    private Uri requestedRoot(AudiopileApplication app) {
        Uri root = new LibraryPreferences(app).getLibraryRoot();
        return root != null && root.toString().equals(getInputData().getString("root")) ? root : null;
    }

    /**
     * Refreshes provider snapshots of every stored playlist through core, without downloading Audio or publishing
     * playlist files. The notification keeps Android from stopping it after a few minutes, for example when the phone
     * is warm; a run that is stopped anyway continues where it ended. Provider failures are counted in the message; an invalid drive Store fails with its own text.
     */
    private Result refreshRemote(AudiopileApplication app, ImportMetrics metrics) throws Exception {
        Uri root = requestedRoot(app);
        if (root == null) return failure(R.string.refresh_library_changed);
        ImportWorkerSupport.show(this, ImportWorkerSupport.foreground(app, getId(),
                R.string.refresh_remote_playlists, app.getString(R.string.updating_song_lists)));
        var preferences = new LibraryPreferences(app);
        PlaylistImportJob.Host host = AndroidImportHost.create(app, root, app.getPlaylistRepository());
        PlaylistImportJob job = new PlaylistImportJob(host, new PlaylistImportJob.Options(
                preferences.getAudioSettings(), preferences.getMaxParallelDownloads(), false));
        try {
            RemoteStoreRefresh.Report report = job.refreshRemote(
                    app.getLibraryConfigurationLock(), getInputData().getLong("since", Long.MAX_VALUE), () -> {
                        checkCancelled();
                        if (requestedRoot(app) == null) throw new InterruptedException();
                    }, (name, done, total) -> setProgressAsync(new Data.Builder()
                            .putString("name", name).putInt("done", done).putInt("total", total).build()), metrics);
            return Result.success(new Data.Builder().putInt("failed", report.failed())
                    .putString("message", app.getString(R.string.remote_playlists_refreshed,
                            report.refreshed(), report.incomplete(), report.failed())).build());
        } catch (ImportFailure failure) {
            if (failure.code() == ImportFailure.Code.DRIVE_STORE_INVALID) {
                return failure(R.string.drive_store_invalid);
            }
            throw failure;
        }
    }

    private void checkCancelled() throws InterruptedException {
        if (isStopped() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private Result failure(int message) {
        return Result.failure(new Data.Builder()
                .putString("message", getApplicationContext().getString(message)).build());
    }

    private Result success(String message) {
        return Result.success(new Data.Builder().putString("message", message).build());
    }
}
