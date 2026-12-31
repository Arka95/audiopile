package com.audiopile.app.ui.playlist;

import android.app.Application;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.Observer;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.core.model.PlaylistDocument;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.importing.providers.youtube.YouTubeRelatedTracks;
import com.audiopile.app.jobs.RecommendedSongWorker;
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.recommendations.RecommendationBatches;
import com.audiopile.app.recommendations.IRelatedTracksSource;
import com.audiopile.app.recommendations.PlaylistRecommendationLoader;
import com.audiopile.app.recommendations.RecommendationDestinations;
import com.audiopile.app.recommendations.TemporaryRecommendationAudio;
import com.audiopile.app.recommendations.RecommendationSnapshots;
import com.audiopile.app.recommendations.RecommendationSettings;
import com.audiopile.app.recommendations.RecommendationPrefetch;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.app.ui.common.Event;
import com.audiopile.app.ui.common.UiState;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.io.File;
import java.io.IOException;

/** Owns online playlist recommendations: related-track fetches, batches, previews and add jobs.
 * Only tracks absent from the library are offered; + queues a download that appends to the playlist.
 */
public final class PlaylistRecommendationsViewModel extends AndroidViewModel {
    public record Batch(List<OnlineTrack> tracks, Set<String> adding, String previewing,
                        boolean partial, boolean hasSeeds, Map<String, Integer> downloadProgress,
                        String choosingDestination, boolean previewPreparing, int previewPercent) {}
    public record AddResult(String title, boolean added, String destination, boolean currentPlaylist) {}
    private final PlaylistRepository repository;
    private final IRelatedTracksSource source = new YouTubeRelatedTracks();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService network = Executors.newFixedThreadPool(3);
    private final Executor main;
    private final RecommendationBatches batches = new RecommendationBatches();
    private static final ExecutorService SNAPSHOT_IO = Executors.newSingleThreadExecutor();
    private final RecommendationSnapshots snapshots;
    private final RecommendationPrefetch prefetch;
    private final Runnable removePreferenceObserver;
    private volatile RecommendationSettings configuration;
    private volatile long previewTransferEpoch;
    private boolean screenActive;
    private final Set<String> added = ConcurrentHashMap.newKeySet();
    private final MutableLiveData<UiState<Batch>> state = new MutableLiveData<>(UiState.idle());
    private final MutableLiveData<Event<AddResult>> addResults = new MutableLiveData<>();
    private final MutableLiveData<Event<Integer>> messages = new MutableLiveData<>();
    private final MutableLiveData<Event<RecommendationDestinations>> destinationChoices = new MutableLiveData<>();
    private final LiveData<List<WorkInfo>> jobs;
    private final Observer<List<WorkInfo>> jobObserver = this::onJobs;
    private final Set<UUID> reportedJobs = new HashSet<>();
    private Set<String> adding = Set.of();
    private Map<String, Integer> downloadProgress = Map.of();
    private MediaPlayer player;
    private AudioFocusRequest audioFocus;
    private TemporaryRecommendationAudio.Lease previewAudio;
    private final Set<IAudioDownloaderFactory> previewTransfers = ConcurrentHashMap.newKeySet();
    private boolean previewPreparing;
    private int previewPercent = -1;
    private String previewing;
    private PlaylistDocument playlist;
    private String playlistName;
    private String libraryRoot;
    private PlaylistRecommendationLoader loader;
    private Future<?> requestTask;
    private final Handler previewHandler = new Handler(Looper.getMainLooper());
    private final Runnable previewTimeout = this::stopPreview;
    private final Runnable previewLoadingTimeout = this::previewFailed;
    private static final long PREVIEW_MILLIS = 30_000;
    private long previewGeneration;
    private boolean partial;
    private boolean successfulSnapshot;
    private long listRevision;
    private boolean cleared;
    private int round;
    private long generation;
    private long destinationGeneration;
    private String choosingDestination;

    public PlaylistRecommendationsViewModel(@NonNull Application application) {
        super(application);
        repository = ((AudiopileApplication) application).getPlaylistRepository();
        snapshots = new RecommendationSnapshots(new File(application.getFilesDir(), "recommendation-lists"));
        main = ContextCompat.getMainExecutor(application);
        var preferences = new LibraryPreferences(application);
        configuration = preferences.getRecommendationSettings();
        batches.setTrackCount(configuration.trackCount());
        prefetch = ((AudiopileApplication) application).getRecommendedAudio().prefetch();
        removePreferenceObserver = preferences.observeRecommendationSettings(
                updated -> main.execute(() -> applyConfiguration(updated)));
        jobs = WorkManager.getInstance(application).getWorkInfosByTagLiveData(RecommendedSongWorker.TAG);
        jobs.observeForever(jobObserver);
    }

    public LiveData<UiState<Batch>> getState() { return state; }
    public LiveData<Event<AddResult>> getAddResults() { return addResults; }
    public LiveData<Event<Integer>> getMessages() { return messages; }
    public LiveData<Event<RecommendationDestinations>> getDestinationChoices() { return destinationChoices; }

    /** Apply live preferences without deleting retained selections, temporary audio or durable work. */
    private void applyConfiguration(RecommendationSettings updated) {
        if (cleared || updated.equals(configuration)) return;
        var previous = configuration;
        configuration = updated;
        if (updated.enabled()) batches.setTrackCount(updated.trackCount());
        if (!updated.enabled()) {
            generation++;
            if (requestTask != null) requestTask.cancel(true);
            previewTransferEpoch++;
            stopPreview();
            cancelDestinationChoice();
            for (var transfer : previewTransfers) transfer.cancel();
            prefetch.close();
            state.setValue(UiState.idle());
            return;
        }
        if (previous.enabled() && previous.trackCount() != updated.trackCount() && successfulSnapshot) {
            listRevision = RecommendationSnapshots.nextRevision();
            if (playlist != null && successfulSnapshot) persist();
            prefetch.retain(batches.visible());
        }
        if (!previous.enabled() && playlist != null) {
            state.setValue(UiState.loading(snapshot()));
            restore(playlist, true);
        } else publish();
    }

    /** Stop obsolete background warming when the screen is hidden; explicit add consumers remain independent. */
    public void setScreenActive(boolean active) {
        screenActive = active;
        if (!active) prefetch.close();
        else publish();
    }

    /** Warm only the current displayed rows after their adapter update, never the entire ranked pool. */
    public void onRowsRendered(List<OnlineTrack> shown) {
        if (!cleared && screenActive && configuration.enabled() && status() != UiState.Status.IDLE
                && status() != UiState.Status.LOADING && snapshot().tracks().equals(shown)) {
            prefetch.rendered(true, shown, listRevision);
        }
    }

    /** Restore this exact playlist's last list locally, retaining its order and persisted removal history.
     * A playlist without a successful list is fetched once each time it is opened; a saved list is only
     * replaced by Refresh.
     */
    public void load(PlaylistDocument document) {
        var root = new LibraryPreferences(getApplication()).getLibraryRoot();
        String currentRoot = root == null ? "" : root.toString();
        boolean changed = playlist == null || !document.getDocumentUri().equals(playlist.getDocumentUri())
                || !currentRoot.equals(libraryRoot);
        if (changed) {
            generation++;
            prefetch.close();
            if (requestTask != null) requestTask.cancel(true);
            cancelDestinationChoice();
            stopPreview();
            playlistName = document.getName();
            libraryRoot = currentRoot;
            batches.reset();
            added.clear();
            loader = new PlaylistRecommendationLoader(source,
                    () -> repository.getLibraryTracks(currentRoot), network);
            partial = false;
            successfulSnapshot = false;
            listRevision = 0;
            round = 0;
            onJobs(jobs.getValue() == null ? List.of() : jobs.getValue());
        }
        playlistName = document.getName();
        playlist = document;
        if (!configuration.enabled()) {
            state.setValue(UiState.idle());
            return;
        }
        if (!changed && status() == UiState.Status.LOADING) return;
        restore(document, changed);
    }

    /**
     * Show the saved list from private snapshots and the local index. {@code opened} is true when the playlist was
     * just opened or recommendations were just enabled; only then may a missing or failed first list be fetched.
     */
    private void restore(PlaylistDocument document, boolean opened) {
        long request = ++generation;
        String root = libraryRoot;
        String uri = document.getDocumentUri();
        PlaylistRecommendationLoader currentLoader = loader;
        if (opened) state.setValue(UiState.loading(snapshot()));
        requestTask = worker.submit(() -> {
            try {
                var aliases = repository.getPlaylistAliases(root);
                var restored = SNAPSHOT_IO.submit(() -> snapshots.load(root, uri, aliases)).get();
                if (opened && (restored == null || !restored.successful())) {
                    restored = snapshots.loadOrFetch(root, uri, aliases, configuration, () -> {
                        if (!configuration.enabled()) throw new InterruptedException();
                        var result = currentLoader.load(document.getEntries(), 0, Set.of());
                        if (!configuration.enabled()) throw new InterruptedException();
                        var initial = new RecommendationBatches(configuration.trackCount());
                        initial.update(result.tracks());
                        return new RecommendationSnapshots.Snapshot(initial.save(), 0, result.partial(), true);
                    });
                }
                var local = new Restored(restored, repository.getCachedLibraryTracks(root));
                main.execute(() -> {
                    if (cleared || request != generation || !configuration.enabled()) return;
                    var saved = local.saved();
                    if (saved == null) return;
                    if (!batches.restoreIfCurrent(saved.batches(), saved.revision(), listRevision)) return;
                    round = saved.round();
                    partial = saved.partial();
                    successfulSnapshot = saved.successful();
                    listRevision = Math.max(listRevision, saved.revision());
                    if (saved.batches().trackCount() != configuration.trackCount()) {
                        listRevision = RecommendationSnapshots.nextRevision();
                    }
                    var beforePruning = batches.visible();
                    batches.pruneOwned(document.getEntries(), local.owned(), added, adding);
                    if (!beforePruning.equals(batches.visible())) listRevision = RecommendationSnapshots.nextRevision();
                    persist();
                    state.setValue(successfulSnapshot ? UiState.success(snapshot()) : UiState.error(snapshot(),
                            getApplication().getString(R.string.recommendations_unavailable)));
                });
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                logFailure(failure);
                main.execute(() -> {
                    if (cleared || request != generation) return;
                    state.setValue(UiState.error(snapshot(),
                            getApplication().getString(R.string.recommendations_unavailable)));
                });
            }
        });
    }

    /** Log only the type of the root cause, so a failed list can be diagnosed without exposing titles or links. */
    private static void logFailure(Exception failure) {
        Throwable cause = failure;
        for (int depth = 0; depth < 8 && cause.getCause() != null; depth++) cause = cause.getCause();
        android.util.Log.w("AudiopileRecommend", "Recommendations failed: " + cause.getClass().getSimpleName());
    }

    private record Restored(RecommendationSnapshots.Snapshot saved, List<LibraryTrack> owned) {}

    /** Drain bounded metadata writes independently of screen teardown; never persist player or job state. */
    private void persist() {
        if (playlist == null || libraryRoot == null) return;
        String root = libraryRoot;
        String uri = playlist.getDocumentUri();
        var saved = new RecommendationSnapshots.Snapshot(
                batches.save(), round, partial, successfulSnapshot, listRevision);
        SNAPSHOT_IO.execute(() -> {
            try { snapshots.save(root, uri, saved); }
            catch (IOException failure) {
                main.execute(() -> {
                    if (!cleared && root.equals(libraryRoot)) {
                        messages.setValue(new Event<>(R.string.recommendations_save_failed));
                    }
                });
            }
        });
    }

    /** Show the next unseen batch; when the pool is exhausted, fetch related tracks for new seeds. */
    public void refresh() {
        stopPreview();
        if (!configuration.enabled() || playlist == null || status() == UiState.Status.LOADING) return;
        prefetch.close();
        if (status() == UiState.Status.ERROR) {
            fetch(successfulSnapshot);
        } else if (partial) {
            fetch(true);
        } else if (status() == UiState.Status.SUCCESS && batches.hasMore()) {
            generation++;
            if (requestTask != null) requestTask.cancel(true);
            batches.next();
            listRevision = RecommendationSnapshots.nextRevision();
            persist();
            publish();
        } else {
            round++;
            fetch(true);
        }
    }

    /** Queue a download + playlist append for a visible suggestion; it leaves future batches. */
    public void add(OnlineTrack track) {
        if (playlist == null || status() == UiState.Status.LOADING || status() == UiState.Status.IDLE
                || added.contains(track.url()) || !isVisible(track)) return;
        enqueue(track, playlist, libraryRoot);
    }

    /** Persist dismissal for this playlist; an already queued permanent addition continues unchanged. */
    public void dismiss(OnlineTrack track) {
        if (!isVisible(track)) return;
        if (track.url().equals(previewing)) stopPreview();
        batches.dismiss(track);
        prefetch.retain(batches.visible());
        listRevision = RecommendationSnapshots.nextRevision();
        persist();
        publish();
    }

    private void enqueue(OnlineTrack track, PlaylistDocument target, String root) {
        stopPreview();
        RecommendedSongWorker.enqueue(getApplication(), track, target, root, playlistName);
        added.add(track.url());
        Set<String> pending = new HashSet<>(adding);
        pending.add(track.url());
        adding = Set.copyOf(pending);
        publish();
    }

    /** Load another writable local destination without downloading or changing either playlist. */
    public void chooseDestination(OnlineTrack track) {
        if (playlist == null || choosingDestination != null || added.contains(track.url())
                || status() == UiState.Status.LOADING || status() == UiState.Status.IDLE || !isVisible(track)) return;
        long request = ++destinationGeneration;
        String root = libraryRoot;
        PlaylistDocument sourcePlaylist = playlist;
        choosingDestination = track.url();
        publish();
        worker.execute(() -> {
            try {
                var choices = ((AudiopileApplication) getApplication()).getLibraryAccess().run(
                        root, repository::loadWritablePlaylistSummaries);
                var selection = new RecommendationDestinations(track, root, sourcePlaylist.getName(),
                        sourcePlaylist.getDocumentUri(), choices);
                main.execute(() -> {
                    if (cleared || request != destinationGeneration) return;
                    choosingDestination = null;
                    publish();
                    destinationChoices.setValue(new Event<>(selection));
                });
            } catch (com.audiopile.app.data.storage.StorageException failure) {
                main.execute(() -> {
                    if (cleared || request != destinationGeneration) return;
                    choosingDestination = null;
                    publish();
                    messages.setValue(new Event<>(R.string.recommendation_destination_unavailable));
                });
            }
        });
    }

    /** Enqueue only an explicit offered selection; stale roots/screens fail rather than changing destinations. */
    public void addToDestination(RecommendationDestinations selection, String chosenUri) {
        if (playlist == null || added.contains(selection.track().url()) || !isVisible(selection.track())) return;
        var current = new LibraryPreferences(getApplication()).getLibraryRoot();
        try {
            PlaylistDocument target = selection.select(current == null ? "" : current.toString(),
                    playlist.getDocumentUri(), chosenUri);
            enqueue(selection.track(), target, selection.root());
        } catch (IllegalArgumentException stale) {
            messages.setValue(new Event<>(R.string.recommendation_destination_unavailable));
        }
    }

    /** Cancel a pending picker load on screen exit; no work request has been created at this stage. */
    public void cancelDestinationChoice() {
        destinationGeneration++;
        choosingDestination = null;
        publish();
    }

    /** Play at most 30 seconds starting one-third in (capped at 60 seconds); never resume main playback. */
    public void togglePreview(OnlineTrack track) {
        if (track.url().equals(previewing)) {
            stopPreview();
            return;
        }
        if (cleared || !isVisible(track)) return;
        stopPreview();
        long request = ++previewGeneration;
        long transferEpoch = previewTransferEpoch;
        previewing = track.url();
        previewPreparing = true;
        previewPercent = -1;
        publish();
        var controller = ((AudiopileApplication) getApplication()).getPlayback().controller().getValue();
        if (controller != null) controller.pause();
        audioFocus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (request == previewGeneration && change < 0) stopPreview();
                }, previewHandler).build();
        AudioManager audio = getApplication().getSystemService(AudioManager.class);
        if (audio.requestAudioFocus(audioFocus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            previewFailed();
            return;
        }
        previewHandler.postDelayed(previewLoadingTimeout, 120_000);
        String requested = track.url();
        String root = libraryRoot;
        network.submit(() -> {
            TemporaryRecommendationAudio.Lease cached = null;
            java.util.concurrent.atomic.AtomicReference<IAudioDownloaderFactory> owned =
                    new java.util.concurrent.atomic.AtomicReference<>();
            try {
                var audioStore = ((AudiopileApplication) getApplication()).getRecommendedAudio();
                String local = audioStore.localAudio(track, root);
                if (local == null) cached = audioStore.acquire(track, () -> {
                    if (Thread.currentThread().isInterrupted() || cleared || transferEpoch != previewTransferEpoch) {
                        throw new InterruptedException();
                    }
                }, percent -> main.execute(() -> {
                    if (!cleared && request == previewGeneration) {
                        previewPercent = percent;
                        publish();
                    }
                }), group -> {
                    var previous = owned.getAndSet(group);
                    if (previous != null) previewTransfers.remove(previous);
                    if (group != null) {
                        previewTransfers.add(group);
                        if (cleared || transferEpoch != previewTransferEpoch) group.cancel();
                    }
                });
                String sourceUri = local != null ? local : android.net.Uri.fromFile(cached.file()).toString();
                TemporaryRecommendationAudio.Lease preparedAudio = cached;
                main.execute(() -> {
                    if (!cleared && request == previewGeneration) {
                        previewAudio = preparedAudio;
                        startPreview(requested, sourceUri, track);
                    } else closePreviewAudio(preparedAudio);
                });
            } catch (Exception failure) {
                closePreviewAudio(cached);
                main.execute(() -> {
                    if (!cleared && request == previewGeneration) {
                        previewFailed(failure instanceof TemporaryRecommendationAudio.FullException
                                ? R.string.recommendation_cache_full : R.string.recommendation_preview_failed);
                    }
                });
            }
        });
    }

    public void stopPreview() {
        previewGeneration++;
        previewHandler.removeCallbacks(previewTimeout);
        previewHandler.removeCallbacks(previewLoadingTimeout);
        previewPreparing = false;
        previewPercent = -1;
        if (audioFocus != null) {
            getApplication().getSystemService(AudioManager.class).abandonAudioFocusRequest(audioFocus);
            audioFocus = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        closePreviewAudio(previewAudio);
        previewAudio = null;
        if (previewing != null) {
            previewing = null;
            publish();
        }
    }

    private void startPreview(String requested, String stream, OnlineTrack track) {
        if (!requested.equals(previewing)) return;
        MediaPlayer media = new MediaPlayer();
        player = media;
        try {
            media.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            media.setDataSource(getApplication(), android.net.Uri.parse(stream));
            media.setOnPreparedListener(prepared -> {
                if (prepared != player) return;
                previewHandler.removeCallbacks(previewLoadingTimeout);
                try {
                    prepared.seekTo((int) Math.min(60_000, track.durationSeconds() * 1000 / 3));
                    prepared.start();
                    if (previewAudio != null) previewAudio.played();
                    previewPreparing = false;
                    publish();
                    previewHandler.postDelayed(previewTimeout, PREVIEW_MILLIS);
                } catch (java.io.IOException | RuntimeException unavailable) {
                    previewFailed();
                }
            });
            media.setOnCompletionListener(done -> { if (done == player) stopPreview(); });
            media.setOnErrorListener((failed, what, extra) -> {
                if (failed == player) previewFailed();
                return true;
            });
            media.prepareAsync();
        } catch (Exception failure) {
            previewFailed();
        }
    }

    private void previewFailed() {
        previewFailed(R.string.recommendation_preview_failed);
    }

    private void previewFailed(int message) {
        stopPreview();
        messages.setValue(new Event<>(message));
    }

    private static void closePreviewAudio(TemporaryRecommendationAudio.Lease audio) {
        if (audio == null) return;
        try { audio.close(); }
        catch (java.io.IOException cleanup) {
            android.util.Log.w("AudiopileRecommend", "Temporary cleanup: " + cleanup.getClass().getSimpleName());
        }
    }

    private boolean isVisible(OnlineTrack track) {
        return configuration.enabled()
                && snapshot().tracks().stream().anyMatch(visible -> visible.url().equals(track.url()));
    }

    /** Fetch missing seeds in parallel, then rank against the library off the main thread.
     * Request generations drop results that finish after a newer load or refresh.
     */
    private void fetch(boolean showNext) {
        if (!configuration.enabled()) return;
        long request = ++generation;
        if (requestTask != null) requestTask.cancel(true);
        state.setValue(UiState.loading(snapshot()));
        List<PlaylistEntry> entries = List.copyOf(playlist.getEntries());
        int seedRound = round;
        Set<String> excluded = Set.copyOf(added);
        PlaylistRecommendationLoader currentLoader = loader;
        var previous = batches.save();
        String root = libraryRoot;
        String uri = playlist.getDocumentUri();
        requestTask = worker.submit(() -> {
            try {
                var saved = snapshots.refresh(root, uri, () -> {
                    if (!configuration.enabled()) throw new InterruptedException();
                    var result = currentLoader.load(entries, seedRound, excluded);
                    if (!configuration.enabled()) throw new InterruptedException();
                    var next = new RecommendationBatches(configuration.trackCount());
                    next.restore(previous);
                    next.update(result.tracks(), showNext);
                    return new RecommendationSnapshots.Snapshot(next.save(), seedRound, result.partial(), true);
                });
                main.execute(() -> {
                    if (cleared || request != generation || !configuration.enabled()) return;
                    partial = saved.partial();
                    batches.restoreKeepingHistory(saved.batches());
                    listRevision = saved.revision();
                    successfulSnapshot = true;
                    persist();
                    state.setValue(UiState.success(snapshot()));
                });
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                logFailure(failure);
                main.execute(() -> {
                    if (cleared || request != generation) return;
                    state.setValue(UiState.error(snapshot(),
                            getApplication().getString(R.string.recommendations_unavailable)));
                });
            }
        });
    }

    /** Track pending add jobs for this playlist and report newly finished ones once. */
    private void onJobs(List<WorkInfo> work) {
        Set<String> pending = new HashSet<>();
        Map<String, Integer> progress = new HashMap<>();
        for (WorkInfo job : work) {
            if ((!RecommendedSongWorker.origin(job).equals(playlistName)
                    && !RecommendedSongWorker.playlist(job).equals(playlistName))
                    || !RecommendedSongWorker.libraryRoot(job).equals(libraryRoot)) continue;
            String url = RecommendedSongWorker.trackUrl(job);
            if (!job.getState().isFinished()) {
                pending.add(url);
                progress.put(url, job.getProgress().getInt(RecommendedSongWorker.KEY_PROGRESS, -1));
                added.add(url);
            } else if (reportedJobs.add(job.getId())) {
                if (adding.contains(url)) {
                    if (job.getState() == WorkInfo.State.SUCCEEDED) {
                        added.add(url);
                        var track = batches.pool().stream().filter(candidate -> candidate.url().equals(url))
                                .findFirst().orElse(null);
                        if (track != null) {
                            batches.dismiss(track);
                            listRevision = RecommendationSnapshots.nextRevision();
                        }
                        persist();
                    } else added.remove(url);
                    String title = job.getOutputData().getString(RecommendedSongWorker.KEY_TITLE);
                    addResults.setValue(new Event<>(new AddResult(title == null ? "" : title,
                            job.getState() == WorkInfo.State.SUCCEEDED, RecommendedSongWorker.playlist(job),
                            RecommendedSongWorker.playlist(job).equals(playlistName))));
                }
            }
        }
        added.addAll(pending);
        adding = Set.copyOf(pending);
        downloadProgress = Map.copyOf(progress);
        if (status() != UiState.Status.IDLE) publish();
    }

    private UiState.Status status() {
        UiState<Batch> current = state.getValue();
        return current == null ? UiState.Status.IDLE : current.getStatus();
    }

    private void publish() {
        if (!configuration.enabled()) {
            state.setValue(UiState.idle());
            return;
        }
        UiState<Batch> current = state.getValue();
        if (current == null || current.getStatus() == UiState.Status.IDLE) return;
        if (current.getStatus() == UiState.Status.LOADING) state.setValue(UiState.loading(snapshot()));
        else if (current.getStatus() == UiState.Status.ERROR) state.setValue(UiState.error(snapshot(), current.getMessage()));
        else state.setValue(UiState.success(snapshot()));
    }

    private Batch snapshot() {
        List<OnlineTrack> visible = new ArrayList<>();
        for (OnlineTrack track : batches.visible()) {
            if (!added.contains(track.url()) || adding.contains(track.url())) visible.add(track);
        }
        boolean hasSeeds = playlist != null && playlist.getEntries().stream()
                .anyMatch(entry -> !entry.getTitle().isBlank());
        return new Batch(List.copyOf(visible), Set.copyOf(adding), previewing, partial,
                hasSeeds, downloadProgress, choosingDestination, previewPreparing, previewPercent);
    }

    @Override protected void onCleared() {
        cleared = true;
        removePreferenceObserver.run();
        previewTransferEpoch++;
        prefetch.close();
        cancelDestinationChoice();
        generation++;
        stopPreview();
        for (var transfer : previewTransfers) transfer.cancel();
        jobs.removeObserver(jobObserver);
        worker.shutdownNow();
        network.shutdownNow();
    }
}
