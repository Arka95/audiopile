package com.audiopile.app.jobs;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.host.AndroidLibraryRoot;
import com.audiopile.core.EnrichmentJob;
import com.audiopile.core.enrichment.EnrichmentReport;
import com.audiopile.core.enrichment.EnrichmentReport.Outcome;
import com.audiopile.core.enrichment.LibraryAudio;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.PlaylistEntry;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fills the missing cover, genre, album and album artist of one audio or of a local playlist through core's
 * {@link EnrichmentJob}, then refreshes the library index and the shown covers.
 *
 * <p>Responsible for the Android side only: the input, audio lengths, notification, cancellation and the result text
 * ({@code message}). A playlist is handled {@link #BATCH} audio files at a time; a batch that leaves some over queues
 * the next one and returns its ID as {@code next} in place of a message. A run that ends early still succeeds, because the audio filled before it stays filled and
 * the jobs queued behind it can go on.
 */
public final class FillDetailsWorker extends Worker {
    private static final long NOTIFICATION_INTERVAL = 700;
    private static final int BATCH = 20;
    private long notified;
    private int started;

    public FillDetailsWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    /** Runs the job for the library it was queued for and reports the outcome as text. */
    @NonNull @Override public Result doWork() {
        AudiopileApplication app = (AudiopileApplication) getApplicationContext();
        LibraryPreferences preferences = new LibraryPreferences(app);
        Uri root = preferences.getLibraryRoot();
        if (root == null || !root.toString().equals(getInputData().getString("root"))) {
            return finished(app.getString(R.string.refresh_library_changed), true);
        }
        ImportMetrics metrics = new ImportMetrics(getId().toString());
        ICancellation cancellation = ImportWorkerSupport.cancellation(this);
        try {
            show("");
            PlaylistRepository repository = app.getPlaylistRepository();
            List<LibraryAudio> audio = audio(repository);
            int start = Math.min(getInputData().getInt("start", 0), audio.size());
            int end = Math.min(start + BATCH, audio.size());
            boolean addCovers = !getInputData().getBoolean("automatic", false)
                    || preferences.getAudioSettings().downloadCoverArt();
            EnrichmentReport report = new EnrichmentJob(
                    new AndroidLibraryRoot(new LibraryFiles(app, root), repository),
                    new File(app.getCacheDir(), "audiopile-fill-details"), app.getLibraryConfigurationLock(),
                    path -> duration(app, repository, root, path), addCovers)
                    .run(audio.subList(start, end), cancellation,
                            (done, total, item) -> update(start + done, audio.size(), item), metrics)
                    .plus(FillDetailsJobs.earlierCounts(getInputData()));
            if (report.count(Outcome.FILLED) > 0) refreshLibrary(app, repository);
            if (report.stopped() == null && end < audio.size()) {
                cancellation.check();
                UUID next = FillDetailsJobs.next(app, getInputData(), getTags(), end, audio.size(), report);
                // A cancel that arrives while the next batch is being queued misses it.
                if (isStopped()) WorkManager.getInstance(app).cancelWorkById(next);
                return Result.success(new Data.Builder().putString("next", next.toString()).build());
            }
            return finished(message(app, report, getInputData().getString("path") != null), report.stopped() != null);
        } catch (InterruptedException cancelled) {
            if (started > 0) refreshLibrary(app, app.getPlaylistRepository());
            Thread.currentThread().interrupt();
            return Result.failure();
        } catch (IOException | StorageException failure) {
            android.util.Log.w("AudiopileDetails", "Filling details failed: " + failure.getClass().getSimpleName());
            return finished(app.getString(R.string.storage_error), true);
        } finally {
            ImportWorkerSupport.saveDiagnostics(app, metrics.snapshot());
        }
    }

    /** Returns the one audio, named after its file, or each file of the playlist once, in playlist order. */
    private List<LibraryAudio> audio(PlaylistRepository repository) throws StorageException {
        String path = getInputData().getString("path");
        if (path != null) return List.of(new LibraryAudio(path, title(path), ""));
        Map<String, LibraryAudio> unique = new LinkedHashMap<>();
        for (PlaylistEntry entry : repository.loadPlaylist(getInputData().getString("playlist")).getEntries()) {
            unique.putIfAbsent(entry.getPath(), new LibraryAudio(entry.getPath(), title(entry), entry.getArtist()));
        }
        return List.copyOf(unique.values());
    }

    private static String title(PlaylistEntry entry) {
        return entry.getTitle().isBlank() ? title(entry.getPath()) : entry.getTitle();
    }

    /** Returns the file name without its folder and extension. */
    private static String title(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** Reads the audio's length in milliseconds, or 0 when Android cannot tell. */
    private static long duration(Context context, PlaylistRepository repository, Uri root, String path) {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try {
            reader.setDataSource(context, repository.resolveAudio(root, path).audioUri());
            String millis = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return millis == null ? 0 : Long.parseLong(millis);
        } catch (StorageException | RuntimeException unreadable) {
            return 0;
        } finally {
            try { reader.release(); } catch (IOException | RuntimeException ignored) {}
        }
    }

    /** Rereads changed files into the library index and lets the screens load the new covers. */
    private static void refreshLibrary(AudiopileApplication app, PlaylistRepository repository) {
        try {
            repository.loadLibraryTracks();
            long generation = repository.getLibraryIndexGeneration();
            ContextCompat.getMainExecutor(app).execute(
                    () -> app.getTrackCoverArt().updateLibraryGeneration(generation));
        } catch (StorageException unavailable) {
            android.util.Log.w("AudiopileDetails", "The library index was not refreshed.");
        }
    }

    /** Shows which audio is being handled in the notification and in Downloads, at most about once per interval. */
    private void update(int done, int total, LibraryAudio audio) {
        started = done + 1;
        long now = SystemClock.elapsedRealtime();
        if (now - notified < NOTIFICATION_INTERVAL) return;
        notified = now;
        String title = ImportWorkData.bounded(audio.title());
        setProgressAsync(new Data.Builder().putInt("done", done).putInt("total", total).putString("title", title).build());
        show(total == 1 ? title : getApplicationContext().getString(R.string.fill_details_progress, done + 1, total, title));
    }

    /** Puts the text in the job's notification; the job also runs without one. */
    private void show(String text) {
        ForegroundInfo notification = ImportWorkerSupport.foreground(
                getApplicationContext(), getId(), R.string.fill_details_running, text);
        try {
            ImportWorkerSupport.show(this, notification);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /** Describes the outcome: the reason a run stopped early, one sentence for one audio, or counts for a playlist. */
    private static String message(Context context, EnrichmentReport report, boolean single) {
        String counts = context.getString(R.string.fill_details_counts, report.count(Outcome.FILLED),
                report.count(Outcome.COMPLETE), report.count(Outcome.NOT_FOUND),
                report.count(Outcome.UNSUPPORTED) + report.count(Outcome.FAILED));
        if (report.stopped() != null) {
            String reason = context.getString(switch (report.stopped()) {
                case OFFLINE -> R.string.fill_details_offline;
                case REFUSED -> R.string.fill_details_refused;
                case BUSY -> R.string.fill_details_busy;
                case UNREADABLE -> R.string.fill_details_unreadable;
            });
            return single || report.counts().isEmpty() ? reason : reason + " " + counts;
        }
        if (!single) return counts;
        for (Outcome outcome : report.counts().keySet()) {
            return context.getString(switch (outcome) {
                case FILLED -> R.string.fill_details_filled;
                case COMPLETE -> R.string.fill_details_complete;
                case NOT_FOUND -> R.string.fill_details_not_found;
                case UNSUPPORTED -> R.string.fill_details_unsupported;
                case FAILED -> R.string.fill_details_failed;
            });
        }
        return counts;
    }

    /** Ends the run with its result text; {@code stopped} says that audio was left over, so Downloads offers Retry. */
    private static Result finished(String message, boolean stopped) {
        return Result.success(new Data.Builder().putString("message", message).putBoolean("stopped", stopped).build());
    }
}
