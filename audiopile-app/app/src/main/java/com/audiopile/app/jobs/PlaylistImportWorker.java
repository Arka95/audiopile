package com.audiopile.app.jobs;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.storage.ImportLibrary;
import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.ImportContracts;
import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.ImportMetrics;
import com.audiopile.app.importing.ImportWorkflow;
import com.audiopile.app.importing.SongRetryHandler;
import com.audiopile.app.importing.audio.AudioSettings;
import com.audiopile.app.importing.audio.NewPipeDownloader;

import org.json.JSONObject;

/** Foreground data-sync boundary; orchestration stays in the testable Java workflow. */
public final class PlaylistImportWorker extends Worker {
    private static final String CHANNEL = "playlist-downloads";
    private volatile NewPipeDownloader.Group downloader;
    private volatile ImportWorkflow.Progress progress;
    private long lastProgress;
    private int parallelLimit;

    public PlaylistImportWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @NonNull @Override public Result doWork() {
        java.util.concurrent.locks.ReentrantLock lock =
                ((AudiopileApplication) getApplicationContext()).getLibraryConfigurationLock();
        try {
            lock.lockInterruptibly();
            try {
                return importPlaylist();
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failure();
        }
    }

    private Result importPlaylist() {
        Context context = getApplicationContext();
        LibraryPreferences preferences = new LibraryPreferences(context);
        parallelLimit = preferences.getMaxParallelDownloads();
        AudioSettings audioSettings = preferences.getAudioSettings();
        if (preferences.getLibraryRoot() == null) return Result.retry();
        String url = getInputData().getString("url");
        if (url == null || url.isBlank()) return Result.failure();
        ImportMetrics metrics = new ImportMetrics(getId().toString());
        LibraryFiles files = null;
        String outcome = "failed";
        int peakOperations = 0;
        try {
            Playlist playlist = new Playlist(url);
            String savedType = getInputData().getString("playlist_type");
            if (savedType != null && !savedType.equals(playlist.type().name())) {
                throw new IllegalArgumentException("The queued playlist type does not match its URL.");
            }
            progress = new ImportWorkflow.Progress("reading_playlist", "", 0, 0, 0, 0, 0, "", 0, 0);
            setForegroundAsync(foreground()).get();
            files = new LibraryFiles(context, preferences.getLibraryRoot());
            SongRetryHandler.Cancellation cancellation = () -> {
                if (isStopped() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            };
            try (CatalogStore store = CatalogStores.open(
                    context, preferences.getLibraryRoot(), preferences.getBackend(), files);
                 NewPipeDownloader.Group audio = new NewPipeDownloader.Group(
                         new java.io.File(context.getCacheDir(), "audiopile-import"),
                         metrics.runId(), audioSettings, cancellation)) {
                downloader = audio;
                ImportLibrary library = new ImportLibrary(files,
                        ((AudiopileApplication) context).getPlaylistRepository());
                ImportWorkflow workflow = new ImportWorkflow(store,
                        ((AudiopileApplication) context).createPlaylistImporters(audio::readPlaylist), audio,
                        parallelLimit, library, new SongRetryHandler(), cancellation, this::update, metrics);
                ImportWorkflow.Report report = workflow.run(
                        new ImportContracts.Request(playlist, getInputData().getBoolean("retry_only", false)));
                outcome = report.failed() > 0 ? "partial" : "completed";
                Data output = data(outcome).putBoolean("count_verified", report.countVerified())
                        .putInt("expected_count", report.expectedCount())
                        .putLong("wall_ms", report.wallMillis()).build();
                return Result.success(output);
            } finally {
                NewPipeDownloader.Group active = downloader;
                if (active != null) {
                    peakOperations = active.peakOperations();
                }
                downloader = null;
            }
        } catch (InterruptedException exception) {
            outcome = "cancelled";
            Thread.currentThread().interrupt();
            return Result.failure(data(outcome).build());
        } catch (Exception exception) {
            ImportFailure failure = ImportFailure.classify(exception);
            Throwable cause = exception;
            for (int depth = 0; depth < 8 && cause.getCause() != null && cause.getCause() != cause; depth++) {
                cause = cause.getCause();
            }
            android.util.Log.e("AudiopileImport", "Import failed: code=" + failure.code().value()
                    + ", type=" + exception.getClass().getSimpleName()
                    + ", cause=" + cause.getClass().getSimpleName());
            return Result.failure(data("failed")
                    .putString("error_code", failure.code().value()).build());
        } finally {
            if (files != null) {
                try {
                    JSONObject record = new JSONObject().put("run_id", metrics.runId())
                            .put("outcome", outcome).put("wall_ms", metrics.wallMillis())
                            .put("download_engine", "newpipe").put("extractor_version", NewPipeDownloader.Group.version())
                            .put("preferred_format", audioSettings.format().extension())
                            .put("preferred_bitrate_kbps", audioSettings.bitrateKbps())
                            .put("download_album_art", audioSettings.downloadArtwork())
                            .put("max_parallel_downloads", parallelLimit).put("peak_audio_operations", peakOperations)
                            .put("action_ms", new JSONObject(metrics.spans()));
                    files.writeDiagnostic(metrics.runId(), record.toString());
                } catch (Exception ignored) {
                    // Diagnostics never change a persisted import outcome.
                }
            }
        }
    }

    @Override public void onStopped() {
        NewPipeDownloader.Group active = downloader;
        if (active != null) active.cancel();
        super.onStopped();
    }

    private synchronized void update(ImportWorkflow.Progress value) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (value.percent() > 0 && progress != null && value.stage().equals(progress.stage())
                && now - lastProgress < 500) return;
        lastProgress = now;
        progress = value;
        setProgressAsync(data(value.stage()).build());
        setForegroundAsync(foreground());
    }

    private Data.Builder data(String stage) {
        Data.Builder builder = new Data.Builder().putString("stage", stage).putInt("parallel_limit", parallelLimit);
        ImportWorkflow.Progress current = progress;
        if (current != null) {
            builder.putString("name", bounded(current.playlistName())).putString("title", bounded(current.title()))
                    .putInt("total", current.total()).putInt("completed", current.completed())
                    .putInt("downloaded", current.downloaded()).putInt("reused", current.reused())
                    .putInt("failed", current.failed()).putInt("attempt", current.attempt())
                    .putInt("percent", current.percent());
        }
        return builder;
    }

    private ForegroundInfo foreground() {
        Context context = getApplicationContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, context.getString(R.string.downloads_tab), NotificationManager.IMPORTANCE_LOW));
        android.app.Notification notification = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_sync).setContentTitle(context.getString(R.string.import_notification))
                .setContentText(progress == null ? "" : bounded(progress.playlistName()))
                .setOnlyAlertOnce(true).setOngoing(true)
                .setContentIntent(android.app.PendingIntent.getActivity(context, 0,
                        new android.content.Intent(context, com.audiopile.app.ui.home.MainActivity.class)
                                .putExtra("show_downloads", true),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE))
                .addAction(0, context.getString(R.string.cancel),
                        WorkManager.getInstance(context).createCancelPendingIntent(getId()))
                .build();
        int id = getId().hashCode() & Integer.MAX_VALUE;
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? new ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                : new ForegroundInfo(id, notification);
    }

    private static String bounded(String value) {
        return value.length() > 250 ? value.substring(0, 250) : value;
    }
}
