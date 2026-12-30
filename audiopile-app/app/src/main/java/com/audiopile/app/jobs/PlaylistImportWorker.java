package com.audiopile.app.jobs;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.ImportMetricReports;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.host.AndroidImportHost;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.model.PlaylistLink;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Foreground data-sync boundary that runs one playlist import through core's {@link PlaylistImportJob}.
 *
 * <p>Responsible only for the Android side of a run: holding the library configuration lock, the foreground
 * notification, throttled progress and final output for WorkManager (see {@link ImportWorkData}), cancellation
 * through {@link #isStopped()}, mapping failures to {@code error_code}, and saving the diagnostics report.
 * Everything that reads, downloads or publishes lives in core and reaches Android storage through the host
 * adapters. WorkManager runs {@link #doWork()} on a background executor, which is what the WebView browser sessions
 * require (they refuse the main thread). Once a run is cancelled, a download blocked in a socket read ends at its
 * network timeout, because core only polls cancellation between transfer steps.
 */
public final class PlaylistImportWorker extends Worker {
    private static final String CHANNEL = "playlist-downloads";
    private static final String READING = "reading_playlist";

    private final ProgressThrottle throttle = new ProgressThrottle(READING);
    private volatile ImportProgress progress;
    private int parallelLimit;

    public PlaylistImportWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    /**
     * Takes the library configuration lock interruptibly, so a library change cannot race the import, then runs it.
     * An interrupt while waiting restores the flag and fails the work without starting an import.
     */
    @NonNull @Override public Result doWork() {
        ReentrantLock lock = ((AudiopileApplication) getApplicationContext()).getLibraryConfigurationLock();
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

    /**
     * Runs the import and converts its outcome into a WorkManager result: success carries the report, cancellation
     * and failures carry a stage and (for failures) the {@code error_code}. The diagnostics report is written in
     * {@code finally} so cancelled and failed runs are still measured.
     */
    private Result importPlaylist() {
        Context context = getApplicationContext();
        LibraryPreferences preferences = new LibraryPreferences(context);
        parallelLimit = preferences.getMaxParallelDownloads();
        if (preferences.getLibraryRoot() == null) return Result.retry();
        String url = getInputData().getString("url");
        if (url == null || url.isBlank()) return Result.failure();
        ImportMetrics metrics = new ImportMetrics(getId().toString(),
                event -> android.util.Log.d("AudiopileMetrics", event.toString()));
        try {
            PlaylistLink link = new PlaylistLink(url);
            String savedType = getInputData().getString("playlist_type");
            if (savedType != null && !savedType.equals(link.type().name())) {
                throw new IllegalArgumentException("The queued playlist type does not match its URL.");
            }
            progress = new ImportProgress(READING, "", 0, 0, 0, 0, 0, "", 0, 0);
            setForegroundAsync(foreground()).get();
            PlaylistImportJob.Host host = AndroidImportHost.create(context, preferences.getLibraryRoot(),
                    ((AudiopileApplication) context).getPlaylistRepository());
            PlaylistImportJob job = new PlaylistImportJob(host, ImportJobOptions.of(preferences.getBackend(),
                    preferences.getAudioSettings(), parallelLimit, getInputData().getBoolean("retry_only", false)));
            ICancellation cancellation = () -> {
                if (isStopped() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            };
            ImportWorkflow.Report report = job.run(url, cancellation, this::update, metrics);
            Data.Builder output = ImportWorkData.stage(ImportWorkData.outcome(report), parallelLimit, progress);
            return Result.success(ImportWorkData.withReport(output, report).build());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failure(data("cancelled").build());
        } catch (Exception exception) {
            ImportFailure failure = ImportFailure.classify(exception);
            Throwable cause = exception;
            for (int depth = 0; depth < 8 && cause.getCause() != null && cause.getCause() != cause; depth++) {
                cause = cause.getCause();
            }
            android.util.Log.e("AudiopileImport", "Import failed: code=" + failure.code().value()
                    + ", type=" + exception.getClass().getSimpleName()
                    + ", cause=" + cause.getClass().getSimpleName());
            return Result.failure(data("failed").putString("error_code", failure.code().value()).build());
        } finally {
            saveDiagnostics(context, metrics.snapshot());
        }
    }

    /** Logs and saves the run's timing report under the cache directory; best effort, never changes the result. */
    private static void saveDiagnostics(Context context, ImportMetrics.Snapshot snapshot) {
        try {
            android.util.Log.i("AudiopileMetrics", ImportMetricReports.render(snapshot));
            ImportMetricReports.save(new File(context.getCacheDir(), "import-metrics"), snapshot);
        } catch (IOException | RuntimeException diagnosticFailure) {
            android.util.Log.w("AudiopileMetrics", "Report unavailable: "
                    + diagnosticFailure.getClass().getSimpleName());
        }
    }

    /**
     * Receives core's progress from any download thread: drops too-frequent percentage ticks, otherwise remembers
     * the update and publishes it as WorkManager progress and a refreshed notification. Synchronized because
     * parallel downloads report concurrently.
     */
    private synchronized void update(ImportProgress value) {
        if (!throttle.admit(value, SystemClock.elapsedRealtime())) return;
        progress = value;
        setProgressAsync(data(value.stage()).build());
        setForegroundAsync(foreground());
    }

    private Data.Builder data(String stage) {
        return ImportWorkData.stage(stage, parallelLimit, progress);
    }

    /**
     * Builds the ongoing low-importance data-sync notification: it names the playlist, opens the Downloads tab when
     * tapped and offers a Cancel action that cancels this work through WorkManager.
     */
    private ForegroundInfo foreground() {
        Context context = getApplicationContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, context.getString(R.string.downloads_tab), NotificationManager.IMPORTANCE_LOW));
        ImportProgress current = progress;
        android.app.Notification notification = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_sync).setContentTitle(context.getString(R.string.import_notification))
                .setContentText(current == null ? "" : ImportWorkData.bounded(current.playlistName()))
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
}
