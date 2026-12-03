package com.audiopile.app.jobs;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.ImportLibrary;
import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.importing.ImportIds;
import com.audiopile.app.importing.ImportWorkflow;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.SongRetryHandler;
import com.audiopile.app.importing.audio.NewPipeDownloader;
import com.audiopile.app.recommendations.OnlineSong;

import java.io.File;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Downloads one recommended online song into the library, then appends it to the target playlist.
 * Holds the library configuration lock like playlist imports, so edits and imports never interleave.
 */
public final class RecommendedSongWorker extends Worker {
    public static final String TAG = "audiopile-recommended-song";
    public static final String KEY_URL = "url";
    public static final String KEY_TITLE = "title";
    public static final String KEY_PLAYLIST = "playlist";
    private static final String CHANNEL = "playlist-downloads";
    private static final String SONG_TAG = "song:";
    private static final String TARGET_TAG = "target:";
    private volatile NewPipeDownloader.Group downloader;

    public RecommendedSongWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    /** Queue a unique download per playlist/song pair; repeated taps keep the pending job. */
    public static void enqueue(Context context, OnlineSong song, String playlistName) {
        Data input = new Data.Builder().putString(KEY_URL, song.url()).putString(KEY_TITLE, song.title())
                .putString("artist", song.artist()).putLong("duration", song.durationSeconds())
                .putString(KEY_PLAYLIST, playlistName).build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(RecommendedSongWorker.class)
                .setInputData(input).addTag(TAG).addTag(SONG_TAG + song.url()).addTag(TARGET_TAG + playlistName)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                "audiopile-recommended:" + ImportIds.hash(playlistName + "\n" + song.url()),
                ExistingWorkPolicy.KEEP, request);
    }

    /** Read the song URL / target playlist a job was queued with, from its tags (available in every state). */
    public static String songUrl(WorkInfo job) { return tag(job, SONG_TAG); }
    public static String playlist(WorkInfo job) { return tag(job, TARGET_TAG); }

    private static String tag(WorkInfo job, String prefix) {
        for (String tag : job.getTags()) if (tag.startsWith(prefix)) return tag.substring(prefix.length());
        return "";
    }

    @NonNull @Override public Result doWork() {
        java.util.concurrent.locks.ReentrantLock lock =
                ((AudiopileApplication) getApplicationContext()).getLibraryConfigurationLock();
        try {
            lock.lockInterruptibly();
            try {
                return downloadAndAdd();
            } finally {
                lock.unlock();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return Result.failure(output());
        }
    }

    private Result downloadAndAdd() throws InterruptedException {
        Context context = getApplicationContext();
        LibraryPreferences preferences = new LibraryPreferences(context);
        String url = getInputData().getString(KEY_URL);
        String playlistName = getInputData().getString(KEY_PLAYLIST);
        if (preferences.getLibraryRoot() == null || url == null || playlistName == null) return Result.failure(output());
        setProgressAsync(output());
        RemoteTrack track = new RemoteTrack(ImportIds.providerSongId(PlaylistType.YOUTUBE, url.substring(url.length() - 11)),
                getInputData().getString(KEY_TITLE), getInputData().getString("artist"), "", 0,
                getInputData().getLong("duration", 0), url);
        SongRetryHandler.Cancellation cancellation = () -> {
            if (isStopped() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        };
        try {
            setForegroundAsync(foreground(track.title())).get();
            PlaylistRepository repository = ((AudiopileApplication) context).getPlaylistRepository();
            LibraryFiles files = new LibraryFiles(context, preferences.getLibraryRoot());
            ImportLibrary library = new ImportLibrary(files, repository);
            ImportWorkflow.ExistingAudio existing = library.existing(track);
            String path;
            if (existing != null) {
                path = existing.path();
            } else {
                try (NewPipeDownloader.Group group = new NewPipeDownloader.Group(
                        new File(context.getCacheDir(), "audiopile-import"), getId().toString(),
                        preferences.getAudioSettings(), cancellation);
                     ImportWorkflow.Downloader song = group.open(track, ignored -> {})) {
                    downloader = group;
                    path = library.save(song.download(track, url, true), track, url);
                } finally {
                    downloader = null;
                }
            }
            cancellation.check();
            repository.addTracks(playlistUri(repository, playlistName), List.of(path));
            return Result.success(output());
        } catch (InterruptedException exception) {
            throw exception;
        } catch (Exception exception) {
            android.util.Log.e("AudiopileRecommend", "Recommended song failed: type="
                    + exception.getClass().getSimpleName());
            return getRunAttemptCount() < 2 && !(exception instanceof StorageException)
                    ? Result.retry() : Result.failure(output());
        }
    }

    /** Resolve the playlist by name because SAF rewrites may replace its document URI. */
    private static String playlistUri(PlaylistRepository repository, String name) throws StorageException {
        for (PlaylistSummary summary : repository.loadPlaylistSummaries()) {
            if (summary.getName().equals(name)) return summary.getDocumentUri();
        }
        throw new StorageException("The playlist is no longer available.");
    }

    @Override public void onStopped() {
        NewPipeDownloader.Group active = downloader;
        if (active != null) active.cancel();
        super.onStopped();
    }

    private Data output() {
        return new Data.Builder().putString(KEY_URL, getInputData().getString(KEY_URL))
                .putString(KEY_TITLE, getInputData().getString(KEY_TITLE))
                .putString(KEY_PLAYLIST, getInputData().getString(KEY_PLAYLIST)).build();
    }

    private ForegroundInfo foreground(String title) {
        Context context = getApplicationContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, context.getString(R.string.downloads_tab), NotificationManager.IMPORTANCE_LOW));
        android.app.Notification notification = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_sync).setContentTitle(context.getString(R.string.recommendation_downloading))
                .setContentText(title).setProgress(0, 0, true).setOnlyAlertOnce(true).setOngoing(true)
                .addAction(0, context.getString(R.string.cancel),
                        WorkManager.getInstance(context).createCancelPendingIntent(getId()))
                .build();
        int id = getId().hashCode() & Integer.MAX_VALUE;
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? new ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                : new ForegroundInfo(id, notification);
    }
}
