package com.audiopile.app.ui.search;

import android.app.Application;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.work.WorkInfo;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.jobs.RecommendedSongWorker;
import com.audiopile.app.recommendations.OnlineRecommender;
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.recommendations.RecommendationDestinations;
import com.audiopile.app.recommendations.YouTubeSongSearch;
import com.audiopile.app.ui.common.Event;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.core.model.PlaylistDocument;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Holds the song search of the Search page across rotation: the searched words, the results and what is happening to
 * each result (downloading, saved or failed). It also queues downloads into a chosen playlist.
 */
public final class SongSearchViewModel extends AndroidViewModel {
    /** What a result's row says about its download. */
    public enum Download { NONE, ACTIVE, SAVED, FAILED }

    /** One result as the page shows it. */
    public record Row(OnlineTrack song, Download download) {}

    /** The results of a search and the links of those already in the library. */
    private record Found(List<OnlineTrack> songs, Set<String> owned) {}

    private final ExecutorService worker = Executors.newFixedThreadPool(2);
    private final YouTubeSongSearch source = new YouTubeSongSearch();
    private final MutableLiveData<UiState<Found>> results = new MutableLiveData<>(UiState.idle());
    private final LiveData<List<WorkInfo>> jobs;
    private final MediatorLiveData<UiState<List<Row>>> rows = new MediatorLiveData<>();
    private final MutableLiveData<Event<RecommendationDestinations>> destinations = new MutableLiveData<>();
    private final MutableLiveData<Event<Integer>> messages = new MutableLiveData<>();
    /** When the download of a song was requested here; it counts as downloading until its job is reported. */
    private final Map<String, Long> requested = new HashMap<>();
    private Future<?> search;
    private String text = "";
    private long searchedAt;
    private int request;

    public SongSearchViewModel(@NonNull Application application) {
        super(application);
        jobs = ImportJobs.downloads(application);
        rows.addSource(results, ignored -> showRows());
        rows.addSource(jobs, ignored -> showRows());
    }

    public LiveData<UiState<List<Row>>> getRows() { return rows; }
    public LiveData<Event<RecommendationDestinations>> getDestinations() { return destinations; }
    public LiveData<Event<Integer>> getMessages() { return messages; }
    public String getText() { return text; }

    /** Searches for the typed words and replaces a search that is still running. Blank text does nothing. */
    public void search(String typed) {
        String wanted = typed.strip();
        if (wanted.isEmpty()) return;
        if (search != null) search.cancel(true);
        text = wanted;
        searchedAt = System.currentTimeMillis();
        requested.clear();
        int current = ++request;
        results.setValue(UiState.loading(null));
        search = worker.submit(() -> {
            UiState<Found> outcome = find(wanted);
            getApplication().getMainExecutor().execute(() -> {
                if (current == request) results.setValue(outcome);
            });
        });
    }

    /** Runs one search off the main thread; any failure becomes the page's error message. */
    private UiState<Found> find(String wanted) {
        try {
            List<OnlineTrack> songs = source.songs(wanted);
            return UiState.success(new Found(songs, owned(songs)));
        } catch (Exception failure) {
            android.util.Log.w("AudiopileSearch", "Search failed: type=" + failure.getClass().getSimpleName());
            return UiState.error(null, getApplication().getString(R.string.search_failed));
        }
    }

    /** Returns the links of results already in the library. An unreadable library only leaves that label out. */
    private Set<String> owned(List<OnlineTrack> songs) {
        String root = libraryRoot();
        if (root.isEmpty()) return Set.of();
        try {
            var library = application().getPlaylistRepository().getCachedLibraryTracks(root);
            Set<String> owned = new HashSet<>();
            for (OnlineTrack song : songs) {
                if (OnlineRecommender.findOwned(song, library) != null) owned.add(song.url());
            }
            return owned;
        } catch (StorageException unavailable) {
            return Set.of();
        }
    }

    /** Shows a result as downloading at once; the job the caller queued takes over when it is reported. */
    public void markRequested(OnlineTrack song) {
        requested.put(song.url(), System.currentTimeMillis());
        showRows();
    }

    /** Loads the local playlists a result can be added to. Nothing is downloaded until one is chosen. */
    public void chooseDestination(OnlineTrack song) {
        String root = libraryRoot();
        if (root.isEmpty()) return;
        worker.execute(() -> {
            try {
                var playlists = application().getLibraryAccess().run(root,
                        application().getPlaylistRepository()::loadWritablePlaylistSummaries);
                destinations.postValue(new Event<>(new RecommendationDestinations(song, root, "", "", playlists)));
            } catch (StorageException unavailable) {
                messages.postValue(new Event<>(R.string.recommendation_destination_unavailable));
            }
        });
    }

    /** Queues the download into the chosen playlist, unless the library changed while the list was open. */
    public void addToPlaylist(RecommendationDestinations selection, String chosenUri) {
        try {
            PlaylistDocument target = selection.select(libraryRoot(), "", chosenUri);
            RecommendedSongWorker.enqueue(getApplication(), selection.track(), target, selection.root());
            markRequested(selection.track());
        } catch (IllegalArgumentException changed) {
            messages.setValue(new Event<>(R.string.recommendation_destination_unavailable));
        }
    }

    /** Combines the results with the download jobs into the rows of the page. */
    private void showRows() {
        UiState<Found> state = results.getValue();
        List<WorkInfo> work = jobs.getValue() == null ? List.of() : jobs.getValue();
        Found found = state.getData();
        List<Row> shown = found == null ? null : found.songs().stream()
                .map(song -> new Row(song, download(song.url(), work, found.owned()))).toList();
        rows.setValue(switch (state.getStatus()) {
            case IDLE -> UiState.idle();
            case LOADING -> UiState.loading(shown);
            case SUCCESS -> UiState.success(shown);
            case ERROR -> UiState.error(shown, state.getMessage());
        });
    }

    /** Decides one result's state from its jobs since this search, a request without a job yet, and the library. */
    private Download download(String url, List<WorkInfo> work, Set<String> owned) {
        WorkInfo latest = null;
        for (WorkInfo job : work) {
            if (!url.equals(ImportJobs.songUrl(job))) continue;
            if (!job.getState().isFinished()) return Download.ACTIVE;
            if (ImportJobs.created(job) >= searchedAt
                    && (latest == null || ImportJobs.created(job) > ImportJobs.created(latest))) latest = job;
        }
        Long asked = requested.get(url);
        if (asked != null && latest == null) return Download.ACTIVE;
        if (latest != null && latest.getState() == WorkInfo.State.SUCCEEDED) return Download.SAVED;
        if (latest != null && latest.getState() == WorkInfo.State.FAILED) return Download.FAILED;
        return owned.contains(url) ? Download.SAVED : Download.NONE;
    }

    private String libraryRoot() {
        Uri root = new LibraryPreferences(getApplication()).getLibraryRoot();
        return root == null ? "" : root.toString();
    }

    private AudiopileApplication application() { return getApplication(); }

    @Override protected void onCleared() {
        worker.shutdownNow();
    }
}
