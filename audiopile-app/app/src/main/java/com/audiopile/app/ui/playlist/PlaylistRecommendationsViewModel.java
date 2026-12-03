package com.audiopile.app.ui.playlist;

import android.app.Application;
import android.media.AudioAttributes;
import android.media.MediaPlayer;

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
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.importing.providers.youtube.YouTubeRelatedSongs;
import com.audiopile.app.jobs.RecommendedSongWorker;
import com.audiopile.app.recommendations.OnlineRecommender;
import com.audiopile.app.recommendations.OnlineSong;
import com.audiopile.app.recommendations.RecommendationBatches;
import com.audiopile.app.recommendations.RelatedSongsSource;
import com.audiopile.app.ui.common.Event;
import com.audiopile.app.ui.common.UiState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Owns online playlist recommendations: related-song fetches, batches, previews and add jobs.
 * Only songs absent from the library are offered; + queues a download that appends to the playlist.
 */
public final class PlaylistRecommendationsViewModel extends AndroidViewModel {
    public record Batch(List<OnlineSong> songs, Set<String> adding, String previewing) {}
    public record AddResult(String title, boolean added) {}
    private final PlaylistRepository repository;
    private final RelatedSongsSource source = new YouTubeRelatedSongs();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService network = Executors.newFixedThreadPool(3);
    private final Executor main;
    private final RecommendationBatches batches = new RecommendationBatches();
    private final Map<String, List<OnlineSong>> related = new ConcurrentHashMap<>();
    private final Set<String> added = ConcurrentHashMap.newKeySet();
    private final MutableLiveData<UiState<Batch>> state = new MutableLiveData<>(UiState.idle());
    private final MutableLiveData<Event<AddResult>> addResults = new MutableLiveData<>();
    private final LiveData<List<WorkInfo>> jobs;
    private final Observer<List<WorkInfo>> jobObserver = this::onJobs;
    private final Set<UUID> reportedJobs = new HashSet<>();
    private Set<String> adding = Set.of();
    private MediaPlayer player;
    private String previewing;
    private PlaylistDocument playlist;
    private String playlistName;
    private int round;
    private boolean jobsSeen;
    private long generation;

    public PlaylistRecommendationsViewModel(@NonNull Application application) {
        super(application);
        repository = ((AudiopileApplication) application).getPlaylistRepository();
        main = ContextCompat.getMainExecutor(application);
        jobs = WorkManager.getInstance(application).getWorkInfosByTagLiveData(RecommendedSongWorker.TAG);
        jobs.observeForever(jobObserver);
    }

    public LiveData<UiState<Batch>> getState() { return state; }
    public LiveData<Event<AddResult>> getAddResults() { return addResults; }

    /** Re-rank for the current playlist; fetches related songs only for seeds not fetched yet.
     * A different playlist resets seen batches, the related cache and refresh rounds.
     */
    public void load(PlaylistDocument document) {
        if (!document.getName().equals(playlistName)) {
            playlistName = document.getName();
            batches.reset();
            related.clear();
            round = 0;
            onJobs(jobs.getValue() == null ? List.of() : jobs.getValue());
        }
        playlist = document;
        fetch(false);
    }

    /** Show the next unseen batch; when the pool is exhausted, fetch related songs for new seeds. */
    public void refresh() {
        stopPreview();
        if (playlist == null || status() == UiState.Status.LOADING) return;
        if (status() == UiState.Status.SUCCESS && batches.hasMore()) {
            batches.next();
            publish();
        } else {
            round++;
            fetch(true);
        }
    }

    /** Queue a download + playlist append for a visible suggestion; it leaves future batches. */
    public void add(OnlineSong song) {
        if (playlistName == null || adding.contains(song.url())) return;
        stopPreview();
        RecommendedSongWorker.enqueue(getApplication(), song, playlistName);
        added.add(song.url());
        Set<String> pending = new HashSet<>(adding);
        pending.add(song.url());
        adding = Set.copyOf(pending);
        publish();
    }

    /** Toggle a streamed preview; pauses the main player and starts a third of the way in. */
    public void togglePreview(OnlineSong song) {
        if (song.url().equals(previewing)) {
            stopPreview();
            return;
        }
        stopPreview();
        previewing = song.url();
        publish();
        var controller = ((AudiopileApplication) getApplication()).getPlayback().controller().getValue();
        if (controller != null) controller.pause();
        String requested = song.url();
        network.execute(() -> {
            try {
                String stream = source.previewStream(requested);
                main.execute(() -> startPreview(requested, stream, song));
            } catch (Exception failure) {
                main.execute(() -> { if (requested.equals(previewing)) stopPreview(); });
            }
        });
    }

    public void stopPreview() {
        if (player != null) {
            player.release();
            player = null;
        }
        if (previewing != null) {
            previewing = null;
            publish();
        }
    }

    private void startPreview(String requested, String stream, OnlineSong song) {
        if (!requested.equals(previewing)) return;
        MediaPlayer media = new MediaPlayer();
        player = media;
        try {
            media.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            media.setDataSource(stream);
            media.setOnPreparedListener(prepared -> {
                if (prepared != player) return;
                prepared.seekTo((int) Math.min(60_000, song.durationSeconds() * 1000 / 3));
                prepared.start();
            });
            media.setOnCompletionListener(done -> { if (done == player) stopPreview(); });
            media.setOnErrorListener((failed, what, extra) -> {
                if (failed == player) stopPreview();
                return true;
            });
            media.prepareAsync();
        } catch (Exception failure) {
            stopPreview();
        }
    }

    /** Fetch missing seeds in parallel, then rank against the library off the main thread.
     * Request generations drop results that finish after a newer load or refresh.
     */
    private void fetch(boolean showNext) {
        long request = ++generation;
        state.setValue(UiState.loading(snapshot()));
        List<PlaylistEntry> entries = List.copyOf(playlist.getEntries());
        int seedRound = round;
        Set<String> excluded = Set.copyOf(added);
        worker.execute(() -> {
            List<String> seeds = OnlineRecommender.seeds(entries, seedRound);
            List<Future<?>> pending = new ArrayList<>();
            for (String seed : seeds) {
                if (related.containsKey(seed)) continue;
                pending.add(network.submit(() -> {
                    try {
                        related.put(seed, source.related(seed));
                    } catch (Exception ignored) {
                        // A failed seed only narrows the pool; other seeds still contribute.
                    }
                }));
            }
            for (Future<?> future : pending) {
                try { future.get(); } catch (Exception interrupted) { return; }
            }
            List<LibraryTrack> library;
            try {
                library = repository.getCachedLibraryTracks();
                if (library.isEmpty()) library = repository.loadLibraryTracks();
            } catch (Exception failure) {
                library = List.of();
            }
            Map<String, List<OnlineSong>> snapshot = new HashMap<>(related);
            List<OnlineSong> ranked = OnlineRecommender.rank(snapshot, entries, library, excluded);
            boolean failed = snapshot.isEmpty() && !seeds.isEmpty();
            main.execute(() -> {
                if (request != generation) return;
                if (failed) {
                    state.setValue(UiState.error(snapshot(),
                            getApplication().getString(R.string.recommendations_unavailable)));
                    return;
                }
                batches.update(ranked);
                if (showNext) batches.next();
                state.setValue(UiState.success(snapshot()));
            });
        });
    }

    /** Track pending add jobs for this playlist and report newly finished ones once. */
    private void onJobs(List<WorkInfo> work) {
        Set<String> pending = new HashSet<>();
        for (WorkInfo job : work) {
            if (!RecommendedSongWorker.playlist(job).equals(playlistName)) continue;
            String url = RecommendedSongWorker.songUrl(job);
            if (!job.getState().isFinished()) {
                pending.add(url);
                added.add(url);
            } else if (reportedJobs.add(job.getId()) && jobsSeen) {
                if (job.getState() == WorkInfo.State.SUCCEEDED) added.add(url); else added.remove(url);
                String title = job.getOutputData().getString(RecommendedSongWorker.KEY_TITLE);
                addResults.setValue(new Event<>(new AddResult(title == null ? "" : title,
                        job.getState() == WorkInfo.State.SUCCEEDED)));
            }
        }
        if (!jobsSeen) for (WorkInfo job : work) reportedJobs.add(job.getId());
        jobsSeen = true;
        adding = Set.copyOf(pending);
        if (status() != UiState.Status.IDLE) publish();
    }

    private UiState.Status status() {
        UiState<Batch> current = state.getValue();
        return current == null ? UiState.Status.IDLE : current.getStatus();
    }

    private void publish() {
        UiState<Batch> current = state.getValue();
        if (current == null || current.getStatus() == UiState.Status.IDLE) return;
        if (current.getStatus() == UiState.Status.LOADING) state.setValue(UiState.loading(snapshot()));
        else if (current.getStatus() == UiState.Status.ERROR) state.setValue(UiState.error(snapshot(), current.getMessage()));
        else state.setValue(UiState.success(snapshot()));
    }

    private Batch snapshot() {
        List<OnlineSong> visible = new ArrayList<>();
        for (OnlineSong song : batches.visible()) {
            if (!added.contains(song.url()) || adding.contains(song.url())) visible.add(song);
        }
        return new Batch(visible, adding, previewing);
    }

    @Override protected void onCleared() {
        generation++;
        previewing = null;
        jobs.removeObserver(jobObserver);
        if (player != null) player.release();
        worker.shutdownNow();
        network.shutdownNow();
    }
}
