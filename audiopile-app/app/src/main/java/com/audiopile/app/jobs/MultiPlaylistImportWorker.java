package com.audiopile.app.jobs;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.host.AndroidImportHost;
import com.audiopile.core.MultiPlaylistImportJob;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.model.PlaylistLink;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Foreground data-sync boundary that runs the Sync of all remote playlists as one job through core's
 * {@link MultiPlaylistImportJob}.
 *
 * <p>Responsible only for the Android side of a run, like {@link PlaylistImportWorker}: the library configuration
 * lock, the foreground notification, throttled progress and the final output for WorkManager (see
 * {@link ImportWorkData}), cancellation through {@link #isStopped()}, mapping failures to {@code error_code} and the
 * diagnostics report. It reads the stored playlist links itself when it starts instead of receiving them in the
 * input data, whose size WorkManager limits; the input carries only the library root it was queued for. Links with
 * their own unfinished single-playlist job are left to that job (see {@link MultiSyncPlan}). A cancelled run still
 * publishes the playlists it had imported, because core publishes in its own {@code finally}. WorkManager runs
 * {@link #doWork()} on a background executor, which the WebView browser sessions require.
 */
public final class MultiPlaylistImportWorker extends Worker {
    private static final String READING = "reading_playlist";

    private final ProgressThrottle throttle = new ProgressThrottle(READING);
    private final Map<String, String> names = new HashMap<>();
    private volatile ImportProgress progress;
    private volatile Reading reading;
    private int parallelLimit;
    private int playlistCount;

    public MultiPlaylistImportWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    /**
     * Takes the library configuration lock interruptibly, so a library change cannot race the sync and no other
     * import runs beside it, then runs the sync. An interrupt while waiting restores the flag and fails the work.
     */
    @NonNull @Override public Result doWork() {
        ReentrantLock lock = ((AudiopileApplication) getApplicationContext()).getLibraryConfigurationLock();
        try {
            lock.lockInterruptibly();
            try {
                return syncPlaylists();
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failure();
        }
    }

    /**
     * Reads the links, runs the job and converts its outcome into a WorkManager result: success carries the report
     * (an empty list succeeds with zero playlists), cancellation and failures carry a stage and, for failures, the
     * {@code error_code}. The diagnostics report is written in {@code finally} from the metrics object this worker
     * owns, so cancelled and failed runs are still measured.
     */
    private Result syncPlaylists() {
        Context context = getApplicationContext();
        LibraryPreferences preferences = new LibraryPreferences(context);
        parallelLimit = preferences.getMaxParallelDownloads();
        Uri root = preferences.getLibraryRoot();
        String queuedRoot = getInputData().getString("library_root");
        if (root == null) return Result.retry();
        if (queuedRoot == null || !queuedRoot.equals(root.toString())) return Result.failure();
        ImportMetrics metrics = new ImportMetrics(getId().toString(),
                event -> android.util.Log.d("AudiopileMetrics", event.toString()));
        try {
            List<String> links = linksToSync((AudiopileApplication) context);
            playlistCount = links.size();
            progress = new ImportProgress(READING, "", 0, 0, 0, 0, 0, "", 0, 0);
            setForegroundAsync(foreground()).get();
            PlaylistImportJob.Host host = AndroidImportHost.create(context, root,
                    ((AudiopileApplication) context).getPlaylistRepository());
            MultiPlaylistImportJob job = new MultiPlaylistImportJob(host, new PlaylistImportJob.Options(
                    preferences.getAudioSettings(), parallelLimit, false), preferences.getDeveloperOptions());
            MultiPlaylistImportJob.Report report = job.run(links, ImportWorkerSupport.cancellation(this),
                    this::update, metrics);
            Data.Builder output = ImportWorkData.syncStage(ImportWorkData.syncOutcome(report), parallelLimit,
                    progress, playlistCount);
            return Result.success(ImportWorkData.withSyncReport(output, report).build());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failure(data("cancelled").build());
        } catch (Exception exception) {
            ImportFailure failure = ImportFailure.classify(exception);
            android.util.Log.e("AudiopileImport", "Sync failed: code=" + failure.code().value()
                    + ", type=" + exception.getClass().getSimpleName());
            return Result.failure(data("failed").putString("error_code", failure.code().value()).build());
        } finally {
            ImportWorkerSupport.saveDiagnostics(context, metrics.snapshot());
        }
    }

    /**
     * Loads the links of all stored remote playlists that a supported Provider recognises and drops those that an
     * unfinished single-playlist job already holds; it queries WorkManager, so it must not run on the main thread.
     */
    private List<String> linksToSync(AudiopileApplication app) throws Exception {
        List<String> stored = new ArrayList<>();
        for (PlaylistSummary summary : app.getRemotePlaylistRepository().loadPlaylistSummaries()) {
            for (PlaylistLink link : app.getPlaylistImporters().fromText(List.of(summary.getRemotePlaylist().url()))) {
                stored.add(link.url());
                names.put(link.url(), summary.getName());
            }
        }
        return MultiSyncPlan.linksToSync(stored, ImportJobs.pendingSources(app));
    }

    /**
     * Receives core's aggregate progress from any download thread: drops too-frequent percentage ticks, otherwise
     * remembers the update and publishes it as WorkManager progress and a refreshed notification. Synchronized
     * because parallel downloads report concurrently.
     */
    private synchronized void update(ImportProgress value) {
        if (!throttle.admit(value, SystemClock.elapsedRealtime())) return;
        if (READING.equals(value.stage())) {
            reading = new Reading(names.getOrDefault(value.title(), ""), value.completed(), value.total());
        } else {
            progress = ImportWorkData.syncProgress(value);
        }
        setProgressAsync(data(value.stage()).build());
        setForegroundAsync(foreground());
    }

    /** Builds the data of one stage; the reading stage also names the playlist being read and its place in the job. */
    private Data.Builder data(String stage) {
        Data.Builder builder = ImportWorkData.syncStage(stage, parallelLimit, progress, playlistCount);
        Reading current = reading;
        return READING.equals(stage) && current != null
                ? ImportWorkData.withReading(builder, current.name(), current.position(), current.total()) : builder;
    }

    /** The playlist link being read: its name when known, its 1-based position and the number of links. */
    private record Reading(String name, int position, int total) {}

    /** Builds the ongoing data-sync notification with the number of playlists; Cancel cancels this work. */
    private ForegroundInfo foreground() {
        return ImportWorkerSupport.foreground(getApplicationContext(), getId(), R.string.sync_notification,
                getApplicationContext().getResources().getQuantityString(R.plurals.sync_playlists_running,
                        playlistCount, playlistCount));
    }
}
