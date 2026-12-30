package com.audiopile.app.jobs;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.host.AndroidImportHost;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.RemoteStoreRefresh;

/**
 * Refreshes local folders or remote playlist metadata in WorkManager without downloading or publishing Audio.
 *
 * <p>The local branch re-reads the library index; the remote branch delegates to core's
 * {@link PlaylistImportJob#refreshRemote}. Both run under the library configuration lock and stop through
 * {@link #isStopped()}; the result's {@code message} output is the text the Playlists screen shows.
 */
public final class PlaylistRefreshWorker extends Worker {
    public PlaylistRefreshWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @NonNull @Override public Result doWork() {
        var app = (AudiopileApplication) getApplicationContext();
        var lock = app.getLibraryConfigurationLock();
        ImportMetrics metrics = new ImportMetrics(getId().toString(),
                event -> android.util.Log.d("AudiopileMetrics", event.toString()));
        try {
            lock.lockInterruptibly();
            try {
                var preferences = new LibraryPreferences(app);
                Uri root = preferences.getLibraryRoot();
                if (root == null || !root.toString().equals(getInputData().getString("root"))) {
                    return failure(R.string.refresh_library_changed);
                }
                checkCancelled();
                return metrics.measure("playlist_refresh", () -> {
                    if (getInputData().getBoolean("remote", false)) {
                        return refreshRemote(app, preferences, root, metrics);
                    }
                    app.getPlaylistRepository().loadPlaylistSummaries();
                    app.getPlaylistRepository().loadLibraryTracks();
                    long generation = app.getPlaylistRepository().getLibraryIndexGeneration();
                    androidx.core.content.ContextCompat.getMainExecutor(app).execute(
                            () -> app.getSongArtwork().updateLibraryGeneration(generation));
                    checkCancelled();
                    return success(app.getString(R.string.local_playlists_refreshed));
                });
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return failure(R.string.refresh_cancelled);
        } catch (Exception failure) {
            android.util.Log.w("AudiopileRefresh", "Refresh failed: " + failure.getClass().getSimpleName());
            return failure(R.string.playlist_refresh_failed);
        }
    }

    /**
     * Refreshes provider snapshots of every stored playlist through core, without downloading Audio or publishing
     * playlist files. Provider failures are counted in the message; an invalid drive Store fails with its own text.
     */
    private Result refreshRemote(AudiopileApplication app, LibraryPreferences preferences, Uri root,
            ImportMetrics metrics) throws Exception {
        PlaylistImportJob.Host host = AndroidImportHost.create(app, root, app.getPlaylistRepository());
        PlaylistImportJob job = new PlaylistImportJob(host, ImportJobOptions.of(preferences.getBackend(),
                preferences.getAudioSettings(), preferences.getMaxParallelDownloads(), false));
        try {
            RemoteStoreRefresh.Report report = job.refreshRemote(this::checkCancelled, metrics);
            return success(app.getString(R.string.remote_playlists_refreshed,
                    report.refreshed(), report.incomplete(), report.failed()));
        } catch (ImportFailure failure) {
            if (failure.code() == ImportFailure.Code.DRIVE_STORE_INVALID) {
                return failure(R.string.drive_catalog_invalid);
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
