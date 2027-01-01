package com.audiopile.app.jobs;

import android.content.Context;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.ForegroundInfo;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.host.AndroidImportHost;
import com.audiopile.core.AudioImportJob;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.model.ProviderTrack;

import java.util.concurrent.locks.ReentrantLock;

/**
 * Foreground data-sync boundary that imports one shared audio link through core's {@link AudioImportJob} and adds the
 * audio to Favourites, whether it was downloaded or already in the library. A new file also gets a
 * {@link FillDetailsJobs} job.
 *
 * <p>Responsible for the Android side only: the library configuration lock, notification, progress and final output
 * (see {@link ImportWorkData}; {@code name} is "title · artist"), cancellation and {@code error_code}. Recommended
 * audio is downloaded by {@link RecommendedSongWorker} and is never added to Favourites.
 */
public final class AudioImportWorker extends Worker {
    private static final String READING = "reading_audio";
    private static final String DOWNLOADING = "downloading_audio";

    private final ProgressThrottle throttle = new ProgressThrottle(READING);
    private volatile ImportProgress progress = progress(READING, "", 0, 0, 0, 0);

    public AudioImportWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    /** Waits interruptibly for the library configuration lock, then runs; an interrupt while waiting starts nothing. */
    @NonNull @Override public Result doWork() {
        ReentrantLock lock = ((AudiopileApplication) getApplicationContext()).getLibraryConfigurationLock();
        try {
            lock.lockInterruptibly();
            try {
                return importAudio();
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failure();
        }
    }

    /**
     * Imports the audio, adds it to Favourites and reports the outcome. A failure while adding fails the job; its
     * retry finds the saved audio and only repeats that last step.
     */
    private Result importAudio() {
        Context context = getApplicationContext();
        LibraryPreferences preferences = new LibraryPreferences(context);
        String url = getInputData().getString("url");
        if (preferences.getLibraryRoot() == null) return Result.retry();
        if (url == null || url.isBlank()) return Result.failure();
        ImportMetrics metrics = new ImportMetrics(getId().toString());
        try {
            setProgressAsync(data(READING).build());
            ImportWorkerSupport.show(this, foreground());
            PlaylistRepository repository = ((AudiopileApplication) context).getPlaylistRepository();
            AudioImportJob job = new AudioImportJob(
                    AndroidImportHost.create(context, preferences.getLibraryRoot(), repository),
                    new PlaylistImportJob.Options(preferences.getAudioSettings(), 1, false));
            AudioImportJob.Result audio = job.run(url, ImportWorkerSupport.cancellation(this),
                    track -> update(progress(DOWNLOADING, label(track), 1, 0, 0, 0)),
                    percent -> update(progress(DOWNLOADING, progress.playlistName(), 1, 0, 0, percent)), metrics);
            if (!audio.reused()) {
                FillDetailsJobs.downloaded(context, preferences.getLibraryRoot().toString(), audio.path());
            }
            repository.addFavourite(audio.path());
            progress = progress("completed", label(audio.track()), 1, 1, audio.reused() ? 1 : 0, 0);
            return Result.success(data("completed").build());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failure(data("cancelled").build());
        } catch (Exception exception) {
            ImportFailure failure = ImportFailure.classify(exception);
            android.util.Log.e("AudiopileImport", "Audio import failed: code=" + failure.code().value()
                    + ", type=" + exception.getClass().getSimpleName());
            return Result.failure(data("failed").putString("error_code", failure.code().value()).build());
        } finally {
            ImportWorkerSupport.saveDiagnostics(context, metrics.snapshot());
        }
    }

    /** Names the audio on its tile and notification as "title · artist". */
    private static String label(ProviderTrack track) {
        return track.artist().isBlank() ? track.title() : track.title() + " · " + track.artist();
    }

    /** Builds the progress of a job with one audio; {@code reused} tells a finished job's audio was already there. */
    private static ImportProgress progress(String stage, String name, int total, int completed, int reused, int percent) {
        return new ImportProgress(stage, name, total, completed, completed - reused, reused, 0, "", 0, percent);
    }

    /** Publishes an update as WorkManager progress and in the notification, dropping too-frequent percentages. */
    private synchronized void update(ImportProgress value) {
        if (!throttle.admit(value, SystemClock.elapsedRealtime())) return;
        progress = value;
        setProgressAsync(data(value.stage()).build());
        setForegroundAsync(foreground());
    }

    private Data.Builder data(String stage) { return ImportWorkData.stage(stage, 1, progress); }

    /** The shared ongoing notification with a Cancel action, naming the audio once it is known. */
    private ForegroundInfo foreground() {
        return ImportWorkerSupport.foreground(getApplicationContext(), getId(), R.string.audio_import_notification,
                ImportWorkData.bounded(progress.playlistName()));
    }
}
