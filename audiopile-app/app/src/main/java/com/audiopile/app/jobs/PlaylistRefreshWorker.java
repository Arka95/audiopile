package com.audiopile.app.jobs;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.catalog.DriveCatalogRefresh;
import com.audiopile.app.data.catalog.RemoteCatalogRefresh;
import com.audiopile.app.data.catalog.SongBlacklist;
import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.importing.ImportMetrics;

/** Refreshes local folders or remote metadata in WorkManager without downloading or publishing audio. */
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
                    if (getInputData().getBoolean("remote", false)) return refreshRemote(app, preferences, root);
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

    /** Union library CSV/database metadata, then refresh provider snapshots with per-source persistence.
     * The importer registry reads provider metadata only; no downloader or M3U publisher is invoked.
     */
    private Result refreshRemote(AudiopileApplication app, LibraryPreferences preferences, Uri root)
            throws Exception {
        var outcome = DriveCatalogRefresh.refresh(app, root, preferences.getBackend());
        if (outcome == DriveCatalogRefresh.Outcome.INVALID_DRIVE_CATALOG) {
            return failure(R.string.drive_catalog_invalid);
        }
        LibraryFiles files = new LibraryFiles(app, root);
        SongBlacklist blacklist = new SongBlacklist(files.csvFiles().read(SongBlacklist.FILE));
        try (var store = CatalogStores.open(app, root, preferences.getBackend(), files)) {
            var refresh = new RemoteCatalogRefresh(store, app.getPlaylistImporters(), blacklist,
                    this::checkCancelled, snapshot -> {
                        if (preferences.getBackend() == CatalogStores.Backend.SQLITE) {
                            CatalogStores.exportPortable(snapshot, files);
                        }
                    });
            RemoteCatalogRefresh.Report report = refresh.run();
            return success(app.getString(R.string.remote_playlists_refreshed,
                    report.refreshed(), report.incomplete(), report.failed()));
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
