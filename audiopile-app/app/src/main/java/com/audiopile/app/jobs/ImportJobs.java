package com.audiopile.app.jobs;

import android.content.Context;
import android.net.Uri;

import androidx.lifecycle.LiveData;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.WorkQuery;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistActions;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.SharedLink;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.io.IOException;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Durable import jobs and their WorkManager identities: one {@link PlaylistImportWorker} job per playlist, whose
 * cancellation or failure never cancels another, one {@link AudioImportWorker} job per shared audio link, and one
 * {@link MultiPlaylistImportWorker} job per library root for the "Sync all remote playlists" action, which reads the stored playlist links itself when it runs.
 */
public final class ImportJobs {
    public static final String TAG = "audiopile-playlist-import";
    /** Marks the all-playlists sync job; the Downloads screen and retry use it to tell it from a single-playlist job. */
    static final String MULTIPLE_TAG = "sync-all";
    /** Marks a job that imports one audio; its link is still stored under {@link #SOURCE_TAG}. */
    static final String AUDIO_TAG = "single-audio";
    /** Stands in {@link #pendingSources} for "every stored remote playlist", because a sync-all job names no link. */
    public static final String ALL_SOURCES = PlaylistActions.IJobs.ALL_SOURCES;
    static final String CREATED_TAG = "created:";
    private static final String SOURCE_TAG = "playlist:";
    static final String JOB_TAG = "job:";
    private ImportJobs() {}

    /** Follows everything Downloads lists: imports, songs being added to a playlist, playlists being filled and remote refreshes. */
    public static LiveData<List<WorkInfo>> downloads(Context context) {
        return WorkManager.getInstance(context).getWorkInfosLiveData(
                WorkQuery.fromTags(List.of(TAG, RecommendedSongWorker.TAG, FillDetailsJobs.PLAYLIST_TAG,
                        PlaylistRefreshJobs.REMOTE_TAG)));
    }

    /** Whether the job downloads one song into a chosen playlist, from recommendations or from Search. */
    public static boolean isSongForPlaylist(WorkInfo job) {
        return job.getTags().contains(RecommendedSongWorker.TAG);
    }

    /** Returns the link of the one song a job downloads, or "" for a job that imports playlists. */
    public static String songUrl(WorkInfo job) {
        if (isSongForPlaylist(job)) return RecommendedSongWorker.trackUrl(job);
        return isAudio(job) ? source(job) : "";
    }

    /** Queues one independent job per link: a playlist import or an audio import, as the link's type says. */
    public static void enqueue(Context context, List<SharedLink> links) {
        List<OneTimeWorkRequest> jobs = new ArrayList<>();
        long created = System.currentTimeMillis();
        for (SharedLink link : links) {
            String identity = java.util.UUID.randomUUID().toString();
            jobs.add(link.type() == LinkType.AUDIO ? audioRequest(link.url(), identity, created++)
                    : request(link.playlist(), false, identity, created++));
        }
        if (!jobs.isEmpty()) WorkManager.getInstance(context).enqueue(jobs);
    }

    /**
     * Queues one job that syncs every stored remote playlist of {@code libraryRoot} (Downloads screen: one item).
     * The unique name is per library root and the policy KEEP, so repeated Sync taps while one is queued or running
     * add nothing; a finished sync does not block the next one. The links are not passed here (WorkManager Data is
     * limited to 10 KB); the worker reads them from the Store when it starts.
     */
    public static void syncAll(Context context, Uri libraryRoot) {
        WorkManager.getInstance(context).enqueueUniqueWork(syncAllName(libraryRoot), ExistingWorkPolicy.KEEP,
                multipleRequest(libraryRoot, java.util.UUID.randomUUID().toString(), System.currentTimeMillis()));
    }

    /** The unique-work name that keeps one sync-all job per library root. */
    static String syncAllName(Uri libraryRoot) {
        return "audiopile-sync-all:" + StableIds.hash(libraryRoot.toString());
    }

    /** Whether the job is the all-playlists sync rather than the import of one playlist. */
    public static boolean isMultiple(WorkInfo job) {
        return job.getTags().contains(MULTIPLE_TAG);
    }

    /** Whether the job imports one audio rather than playlists. */
    public static boolean isAudio(WorkInfo job) {
        return job.getTags().contains(AUDIO_TAG);
    }

    /**
     * Read pending source identities off the UI thread with a bounded WorkManager wait.
     * Deletion uses the complete set; individual sync suppresses already active sources.
     */
    public static Set<String> pendingSources(Context context) throws IOException {
        return activeSources(await(WorkManager.getInstance(context).getWorkInfosByTag(TAG)));
    }

    /**
     * Maps the unfinished jobs to the playlist link each one imports; an unfinished sync-all job contributes
     * {@link #ALL_SOURCES}, so the set is non-empty exactly when something is queued or running.
     */
    static Set<String> activeSources(List<WorkInfo> work) {
        return work.stream().filter(job -> !job.getState().isFinished())
                .map(job -> isMultiple(job) ? ALL_SOURCES : source(job)).collect(Collectors.toSet());
    }

    /** Persist an individual sync request before reporting it queued to the UI.
     * The same unique-work name keeps repeated taps from creating duplicate refresh jobs.
     */
    public static void syncAndWait(Context context, PlaylistLink playlist) throws IOException {
        await(WorkManager.getInstance(context).enqueueUniqueWork(
                "audiopile-sync:" + StableIds.hash(playlist.url()), ExistingWorkPolicy.KEEP,
                request(playlist, false, java.util.UUID.randomUUID().toString(), System.currentTimeMillis()))
                .getResult());
    }

    private static <T> T await(com.google.common.util.concurrent.ListenableFuture<T> result) throws IOException {
        try {
            return result.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("The playlist action was interrupted.", exception);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException exception) {
            throw new IOException("Unable to confirm download queue status.", exception);
        }
    }

    /** Cancels an unfinished job; filling a playlist is cancelled with all of its batches. */
    public static void cancel(Context context, WorkInfo job) {
        if (FillDetailsJobs.isPlaylist(job)) FillDetailsJobs.cancel(context, job);
        else WorkManager.getInstance(context).cancelWorkById(job.getId());
    }

    /** Give an eligible failed job a new attempt budget while retaining its visible job identity.
     * Unique work suppresses repeated taps while an attempt is queued or running.
     */
    public static void retry(Context context, WorkInfo job) {
        if (!canRetry(job)) return;
        String identity = identity(job);
        long created = Math.max(System.currentTimeMillis(), created(job) + 1);
        if (isSongForPlaylist(job)) {
            RecommendedSongWorker.retry(context, job, identity, created);
            return;
        }
        if (FillDetailsJobs.isPlaylist(job)) {
            Uri root = new LibraryPreferences(context).getLibraryRoot();
            if (root != null) FillDetailsJobs.retry(context, root.toString(), job, created);
            return;
        }
        if (PlaylistRefreshJobs.isRemote(job)) {
            Uri root = new LibraryPreferences(context).getLibraryRoot();
            if (root != null) PlaylistRefreshJobs.retry(context, root.toString(), job, created);
            return;
        }
        OneTimeWorkRequest attempt;
        if (isMultiple(job)) {
            Uri root = new LibraryPreferences(context).getLibraryRoot();
            if (root == null) return;
            attempt = multipleRequest(root, identity, created);
        } else if (isAudio(job)) {
            attempt = audioRequest(source(job), identity, created);
        } else {
            attempt = request(new PlaylistLink(source(job)), hasImportedTracks(job), identity, created);
        }
        WorkManager.getInstance(context).enqueueUniqueWork(
                "audiopile-retry:" + identity, ExistingWorkPolicy.KEEP, attempt);
    }

    /** Whether a finished job can be attempted again: it failed, or it finished with failed Tracks or playlists. */
    public static boolean canRetry(WorkInfo job) {
        if (isSongForPlaylist(job)) return RecommendedSongWorker.canRetry(job);
        if (FillDetailsJobs.isPlaylist(job)) return FillDetailsJobs.canRetry(job);
        return job.getState() == WorkInfo.State.FAILED
                || (job.getState() == WorkInfo.State.SUCCEEDED && (job.getOutputData().getInt("failed", 0) > 0
                || job.getOutputData().getInt("playlists_failed", 0) > 0));
    }

    public static boolean hasImportedTracks(WorkInfo job) {
        if (ImportErrorCodes.isSourceFailure(job.getOutputData().getString("error_code"))) return false;
        String name = job.getOutputData().getString("name");
        return name != null && !name.isBlank() && job.getOutputData().getInt("total", 0) > 0;
    }

    /** Remove only a logical job whose latest attempt has finished.
     * Rechecking current work prevents a stale failed tile from hiding a running retry.
     */
    public static boolean canRemove(List<WorkInfo> work, WorkInfo target) {
        return latestAttempts(work).stream().anyMatch(job -> identity(job).equals(identity(target))
                && job.getState().isFinished());
    }

    /** Filter whole logical histories, retaining active jobs even if an old record was removed.
     * Separate shares of the same playlist remain independent.
     */
    public static List<WorkInfo> visibleAttempts(List<WorkInfo> work, java.util.Set<String> removed) {
        return latestAttempts(work).stream()
                .filter(job -> !job.getState().isFinished() || !removed.contains(identity(job))).toList();
    }

    public static String identity(WorkInfo job) {
        for (String tag : job.getTags()) if (tag.startsWith(JOB_TAG)) return tag.substring(JOB_TAG.length());
        return job.getId().toString();
    }

    /** Show the latest attempt of each logical job without merging independent shares of one URL.
     * Old requests without identity tags use their original WorkManager UUID as the root identity.
     */
    public static List<WorkInfo> latestAttempts(List<WorkInfo> work) {
        java.util.Map<String, WorkInfo> latest = new java.util.LinkedHashMap<>();
        for (WorkInfo job : work) {
            latest.merge(identity(job), job, (previous, next) -> created(next) > created(previous)
                    ? next : previous);
        }
        return new ArrayList<>(latest.values());
    }

    private static OneTimeWorkRequest request(PlaylistLink playlist, boolean retryOnly, String identity, long created) {
        return job(PlaylistImportWorker.class, new Data.Builder().putString("url", playlist.url())
                .putString("playlist_type", playlist.type().name()).putBoolean("retry_only", retryOnly).build(),
                identity, created).addTag(SOURCE_TAG + playlist.url()).build();
    }

    /** Builds the request for one audio link. */
    private static OneTimeWorkRequest audioRequest(String url, String identity, long created) {
        return job(AudioImportWorker.class, new Data.Builder().putString("url", url).build(), identity, created)
                .addTag(AUDIO_TAG).addTag(SOURCE_TAG + url).build();
    }

    /** The parts every import request shares: input, identity tags, the network requirement and the backoff. */
    private static OneTimeWorkRequest.Builder job(Class<? extends androidx.work.ListenableWorker> worker, Data input,
            String identity, long created) {
        return new OneTimeWorkRequest.Builder(worker).setInputData(input)
                .addTag(TAG).addTag(JOB_TAG + identity).addTag(CREATED_TAG + created)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS);
    }

    /** Builds the sync-all request: only the library root travels in Data, the links are read by the worker. */
    private static OneTimeWorkRequest multipleRequest(Uri libraryRoot, String identity, long created) {
        return job(MultiPlaylistImportWorker.class,
                new Data.Builder().putString("library_root", libraryRoot.toString()).build(), identity, created)
                .addTag(MULTIPLE_TAG).build();
    }

    public static String source(androidx.work.WorkInfo job) {
        for (String tag : job.getTags()) if (tag.startsWith(SOURCE_TAG)) return tag.substring(SOURCE_TAG.length());
        return "";
    }

    public static Long created(androidx.work.WorkInfo job) {
        for (String tag : job.getTags()) {
            if (tag.startsWith(CREATED_TAG)) {
                try { return Long.parseLong(tag.substring(CREATED_TAG.length())); } catch (NumberFormatException ignored) { return 0L; }
            }
        }
        return 0L;
    }
}
