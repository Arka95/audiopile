package com.audiopile.app.jobs;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;

import androidx.annotation.StringRes;
import androidx.core.app.NotificationCompat;
import androidx.work.ForegroundInfo;
import androidx.work.ListenableWorker;
import androidx.work.WorkManager;
import androidx.work.Worker;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.ImportMetricReports;
import com.audiopile.app.ui.home.DownloadsActivity;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;

import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

/**
 * Android pieces the download, fill-details and refresh jobs share: the foreground data-sync notification, the cancellation check that maps WorkManager's stop signal to core, and the diagnostics report.
 *
 * <p>Stateless; each method takes what it needs from the calling worker so the workers differ only in what they run.
 */
final class ImportWorkerSupport {
    private static final String CHANNEL = "playlist-downloads";

    private ImportWorkerSupport() {}

    /**
     * Builds the ongoing low-importance data-sync notification of a job: {@code title} and {@code text} describe it,
     * tapping it opens the Downloads screen, and its Cancel action cancels the work {@code id} through WorkManager. The
     * notification channel is created on first use; the notification id is derived from the work id so concurrent
     * jobs never share one.
     */
    static ForegroundInfo foreground(Context context, UUID id, @StringRes int title, String text) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, context.getString(R.string.downloads_tab), NotificationManager.IMPORTANCE_LOW));
        android.app.Notification notification = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_sync).setContentTitle(context.getString(title))
                .setContentText(text).setOnlyAlertOnce(true).setOngoing(true)
                .setContentIntent(PendingIntent.getActivity(context, 0,
                        DownloadsActivity.createIntent(context, null),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .addAction(0, context.getString(R.string.cancel),
                        WorkManager.getInstance(context).createCancelPendingIntent(id))
                .build();
        int notificationId = id.hashCode() & Integer.MAX_VALUE;
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? new ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                : new ForegroundInfo(notificationId, notification);
    }

    /**
     * Shows the job's notification and waits until it is up. Android can refuse it while the app is in the background
     * or after its daily limit; that is logged and the job runs on without one.
     */
    static void show(ListenableWorker worker, ForegroundInfo notification) throws InterruptedException {
        try {
            worker.setForegroundAsync(notification).get();
        } catch (ExecutionException refused) {
            android.util.Log.w("AudiopileJobs", "The notification is unavailable: "
                    + refused.getCause().getClass().getSimpleName());
        }
    }

    /**
     * Returns the cancellation core polls between steps: it throws {@link InterruptedException} once WorkManager has
     * stopped the worker or its thread is interrupted, which is how both a user cancel and a system stop end a run.
     */
    static ICancellation cancellation(Worker worker) {
        return () -> {
            if (worker.isStopped() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        };
    }

    /** Logs and saves the run's timing report under the cache directory; best effort, never changes the result. */
    static void saveDiagnostics(Context context, ImportMetrics.Snapshot snapshot) {
        try {
            android.util.Log.i("AudiopileMetrics", ImportMetricReports.render(snapshot));
            ImportMetricReports.save(new File(context.getCacheDir(), "import-metrics"), snapshot);
        } catch (IOException | RuntimeException diagnosticFailure) {
            android.util.Log.w("AudiopileMetrics", "Report unavailable: "
                    + diagnosticFailure.getClass().getSimpleName());
        }
    }
}
