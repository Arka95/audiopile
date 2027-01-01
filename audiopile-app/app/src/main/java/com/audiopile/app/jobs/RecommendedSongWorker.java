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
import com.audiopile.core.model.PlaylistDocument;
import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.host.AndroidLibraryRoot;
import com.audiopile.core.library.ImportLibrary;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.StableIds;
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.recommendations.RecommendedAudio;
import com.audiopile.app.recommendations.TemporaryRecommendationAudio;

import java.io.File;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Downloads one recommended online track into the library, appends it to the target playlist and queues
 * {@link FillDetailsJobs} for a new file.
 * Holds the library configuration lock like playlist imports, so edits and imports never interleave.
 */
public final class RecommendedSongWorker extends Worker {
    public static final String TAG = "audiopile-recommended-song";
    public static final String KEY_URL = "url";
    public static final String KEY_TITLE = "title";
    public static final String KEY_PLAYLIST = "playlist";
    public static final String KEY_PROGRESS = "download_progress";
    private static final String KEY_ROOT = "library_root";
    private static final String KEY_PLAYLIST_URI = "playlist_uri";
    private static final String CHANNEL = "playlist-downloads";
    private static final String TRACK_TAG = "song:";
    private static final String TARGET_TAG = "target:";
    private static final String ROOT_TAG = "root:";
    private static final String ORIGIN_TAG = "origin:";
    private static final String TITLE_TAG = "title:";
    private static final String ARTIST_TAG = "artist:";
    private static final String SECONDS_TAG = "seconds:";
    private static final String PLAYLIST_URI_TAG = "playlist-uri:";
    private volatile IAudioDownloaderFactory downloader;
    private volatile int downloadPercent = -1;

    public RecommendedSongWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    /** Queue a unique download per playlist/track pair; repeated taps keep the pending job. */
    public static void enqueue(Context context, OnlineTrack track, PlaylistDocument playlist, String libraryRoot) {
        enqueue(context, track, playlist, libraryRoot, playlist.getName());
    }

    /** Use the chosen document as destination and retain source attribution solely for screen progress/results. */
    public static void enqueue(Context context, OnlineTrack track, PlaylistDocument playlist,
                               String libraryRoot, String originName) {
        enqueue(context, track, playlist.getName(), playlist.getDocumentUri(), libraryRoot, originName,
                java.util.UUID.randomUUID().toString(), System.currentTimeMillis());
    }

    /** Whether a failed job can be attempted again; jobs queued by older versions lack the playlist to retry with. */
    static boolean canRetry(WorkInfo job) {
        return job.getState() == WorkInfo.State.FAILED && !tag(job, PLAYLIST_URI_TAG).isEmpty();
    }

    /** Queues a failed job again under its visible identity, rebuilding the request from its tags because
     * WorkManager does not give back the input of a job.
     */
    static void retry(Context context, WorkInfo job, String identity, long created) {
        OnlineTrack track = new OnlineTrack(trackUrl(job), title(job), tag(job, ARTIST_TAG),
                Long.parseLong(tag(job, SECONDS_TAG)));
        enqueue(context, track, playlist(job), tag(job, PLAYLIST_URI_TAG), libraryRoot(job), origin(job),
                identity, created);
    }

    /** Builds and queues the request. What the Downloads screen shows or retries is repeated in the tags. */
    private static void enqueue(Context context, OnlineTrack track, String playlistName, String playlistUri,
                                String libraryRoot, String originName, String identity, long created) {
        Data input = new Data.Builder().putString(KEY_URL, track.url()).putString(KEY_TITLE, track.title())
                .putString("artist", track.artist()).putLong("duration", track.durationSeconds())
                .putString(KEY_PLAYLIST, playlistName).putString(KEY_PLAYLIST_URI, playlistUri)
                .putString(KEY_ROOT, libraryRoot).build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(RecommendedSongWorker.class)
                .setInputData(input).addTag(TAG).addTag(TRACK_TAG + track.url())
                .addTag(TARGET_TAG + playlistName).addTag(ROOT_TAG + libraryRoot)
                .addTag(ORIGIN_TAG + originName).addTag(TITLE_TAG + track.title())
                .addTag(ARTIST_TAG + track.artist()).addTag(SECONDS_TAG + track.durationSeconds())
                .addTag(PLAYLIST_URI_TAG + playlistUri).addTag(ImportJobs.JOB_TAG + identity)
                .addTag(ImportJobs.CREATED_TAG + created)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build();
        WorkManager.getInstance(context).enqueueUniqueWork(
                "audiopile-recommended:" + StableIds.hash(libraryRoot + "\n"
                        + playlistName + "\n" + track.url()),
                ExistingWorkPolicy.KEEP, request);
    }

    /** Read the track URL / target playlist a job was queued with, from its tags (available in every state). */
    public static String trackUrl(WorkInfo job) { return tag(job, TRACK_TAG); }
    public static String title(WorkInfo job) { return tag(job, TITLE_TAG); }
    public static String playlist(WorkInfo job) { return tag(job, TARGET_TAG); }
    public static String libraryRoot(WorkInfo job) { return tag(job, ROOT_TAG); }
    public static String origin(WorkInfo job) {
        String origin = tag(job, ORIGIN_TAG);
        return origin.isEmpty() ? playlist(job) : origin;
    }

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
        String playlistUri = getInputData().getString(KEY_PLAYLIST_URI);
        String capturedRoot = getInputData().getString(KEY_ROOT);
        if (preferences.getLibraryRoot() == null || url == null || playlistUri == null
                || !preferences.getLibraryRoot().toString().equals(capturedRoot)) return Result.failure(output());
        setProgressAsync(output());
        ICancellation cancellation = () -> {
            if (isStopped() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        };
        try {
            url = YouTubeLinks.canonicalVideo(url);
            OnlineTrack track = new OnlineTrack(url, getInputData().getString(KEY_TITLE),
                    getInputData().getString("artist"), getInputData().getLong("duration", 0));
            ProviderTrack providerTrack = RecommendedAudio.track(track);
            cancellation.check();
            PlaylistRepository repository = ((AudiopileApplication) context).getPlaylistRepository();
            // Validate the captured document before downloading; never fall back to a same-name replacement.
            PlaylistDocument target = repository.loadPlaylist(playlistUri);
            ImportWorkerSupport.show(this, foreground(providerTrack.title(), -1));
            RecommendedTrackProgress progress = new RecommendedTrackProgress(percent -> {
                if (isStopped()) return;
                downloadPercent = percent;
                setProgressAsync(output());
                setForegroundAsync(foreground(providerTrack.title(), percent));
            });
            LibraryFiles files = new LibraryFiles(context, preferences.getLibraryRoot());
            ImportLibrary library = new ImportLibrary(new AndroidLibraryRoot(files, repository), repository,
                    new ImportMetrics(getId().toString()));
            TemporaryRecommendationAudio.Lease cached = null;
            try {
                ExistingAudio existing = library.existing(providerTrack);
                if (existing != null) {
                    cancellation.check();
                    repository.addTracks(target.getDocumentUri(), List.of(existing.path()));
                } else {
                    cached = ((AudiopileApplication) context).getRecommendedAudio().acquire(
                            track, cancellation, progress, factory -> downloader = factory);
                    String sourceUrl = url;
                    cached.publish(audio -> {
                        cancellation.check();
                        String path = library.save(audio, providerTrack, sourceUrl);
                        FillDetailsJobs.downloaded(context, capturedRoot, path);
                        cancellation.check();
                        repository.addTracks(target.getDocumentUri(), List.of(path));
                    });
                }
                try {
                    new com.audiopile.app.recommendations.RecommendationSnapshots(
                            new java.io.File(context.getFilesDir(), "recommendation-lists"))
                            .added(capturedRoot, track);
                } catch (java.io.IOException persistence) {
                    android.util.Log.w("AudiopileRecommend",
                            "Recommendation pruning: " + persistence.getClass().getSimpleName());
                }
                downloadPercent = 100;
                return Result.success(output());
            } finally {
                downloader = null;
                if (cached != null) {
                    try { cached.close(); }
                    catch (java.io.IOException cleanup) {
                        android.util.Log.w("AudiopileRecommend", "Temporary cleanup: "
                                + cleanup.getClass().getSimpleName());
                    }
                }
            }
        } catch (InterruptedException exception) {
            throw exception;
        } catch (Exception exception) {
            android.util.Log.e("AudiopileRecommend", "Recommended song failed: type="
                    + exception.getClass().getSimpleName());
            return shouldRetry(exception, getRunAttemptCount()) ? Result.retry() : Result.failure(output());
        }
    }

    /** Retry only transport/rate-limit failures, at most twice; storage and invalid destinations are terminal. */
    static boolean shouldRetry(Throwable failure, int attempt) {
        if (attempt >= 2 || failure instanceof StorageException) return false;
        for (int depth = 0; failure != null && depth < 16; depth++, failure = failure.getCause()) {
            ImportFailure.Code code = ImportFailure.classify(failure).code();
            if (code == ImportFailure.Code.TRANSIENT || code == ImportFailure.Code.RATE_LIMITED) return true;
            if (failure instanceof ImportFailure) return false;
            if (failure instanceof java.net.UnknownHostException
                    || failure instanceof java.net.SocketException) return true;
        }
        return false;
    }

    @Override public void onStopped() {
        IAudioDownloaderFactory active = downloader;
        if (active != null) active.cancel();
        super.onStopped();
    }

    private Data output() {
        return new Data.Builder().putString(KEY_URL, getInputData().getString(KEY_URL))
                .putString(KEY_TITLE, getInputData().getString(KEY_TITLE))
                .putString(KEY_PLAYLIST, getInputData().getString(KEY_PLAYLIST))
                .putInt(KEY_PROGRESS, downloadPercent).build();
    }

    private ForegroundInfo foreground(String title, int percent) {
        Context context = getApplicationContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, context.getString(R.string.downloads_tab), NotificationManager.IMPORTANCE_LOW));
        android.app.Notification notification = new NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_sync).setContentTitle(context.getString(R.string.recommendation_downloading))
                .setContentText(title).setProgress(100, Math.max(0, percent), percent < 0)
                .setOnlyAlertOnce(true).setOngoing(true)
                .setContentIntent(android.app.PendingIntent.getActivity(context, 0,
                        com.audiopile.app.ui.home.DownloadsActivity.createIntent(context, null),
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
