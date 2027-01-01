package com.audiopile.app.ui.home;

import android.app.Application;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.data.storage.RemotePlaylistRepository;
import com.audiopile.core.importing.PlaylistImporterRegistry;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.app.ui.common.Event;
import com.audiopile.app.ui.common.UiState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class MainViewModel extends AndroidViewModel {
    private final PlaylistRepository repository;
    private final RemotePlaylistRepository remoteRepository;
    private final PlaylistImporterRegistry importers;
    private final Executor mainExecutor;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<UiState<List<PlaylistSummary>>> playlists =
            new MutableLiveData<>(UiState.idle());
    private volatile List<PlaylistSummary> sourcePlaylists = List.of();
    private volatile boolean ascending = true;
    private boolean showingRemotePlaylists;
    private boolean preparingSync;
    private long loadGeneration;
    private final MutableLiveData<Event<UiState<List<PlaylistLink>>>> syncRequests = new MutableLiveData<>();

    public MainViewModel(@NonNull Application application) {
        super(application);
        AudiopileApplication app = (AudiopileApplication) application;
        repository = app.getPlaylistRepository();
        remoteRepository = app.getRemotePlaylistRepository();
        importers = app.getPlaylistImporters();
        mainExecutor = ContextCompat.getMainExecutor(application);
    }

    public LiveData<UiState<List<PlaylistSummary>>> getPlaylists() {
        return playlists;
    }

    public boolean isConfigured() {
        return repository.isConfigured();
    }

    public boolean isAscending() {
        return ascending;
    }

    public boolean isShowingRemotePlaylists() { return showingRemotePlaylists; }
    public boolean isPreparingSync() { return preparingSync; }
    public LiveData<Event<UiState<List<PlaylistLink>>>> getSyncRequests() { return syncRequests; }

    public void selectPlaylistSource(boolean remote) {
        if (showingRemotePlaylists == remote) return;
        showingRemotePlaylists = remote;
        loadPlaylists(true);
    }

    public void configureDirectory(Uri uri) {
        repository.setLibraryRoot(uri);
        refresh();
    }

    public void refresh() {
        loadPlaylists(false);
    }

    /** Load the selected local or remote snapshot without allowing an older mode to replace it.
     * Results are committed on the UI executor after checking the captured request generation.
     */
    private void loadPlaylists(boolean clearPrevious) {
        UiState<List<PlaylistSummary>> current = playlists.getValue();
        List<PlaylistSummary> currentData = clearPrevious ? List.of() : current == null ? null : current.getData();
        boolean remote = showingRemotePlaylists;
        long generation = ++loadGeneration;
        if (clearPrevious) sourcePlaylists = List.of();
        playlists.setValue(UiState.loading(currentData));
        executor.execute(() -> {
            try {
                List<PlaylistSummary> loaded = remote ? remoteRepository.loadPlaylistSummaries()
                        : repository.loadPlaylistSummaries();
                mainExecutor.execute(() -> {
                    if (generation != loadGeneration) return;
                    sourcePlaylists = loaded;
                    playlists.setValue(UiState.success(sorted(sourcePlaylists, ascending)));
                });
            } catch (StorageException exception) {
                mainExecutor.execute(() -> {
                    if (generation == loadGeneration) {
                        playlists.setValue(UiState.error(currentData, exception.getMessage()));
                    }
                });
            }
        });
    }

    /** Resolve every supported Store source off the UI thread for the ordinary import workflow.
     * The one-shot result prevents screen recreation from submitting the same refresh again.
     */
    public void refreshRemotePlaylists() {
        if (preparingSync || !showingRemotePlaylists) return;
        preparingSync = true;
        syncRequests.setValue(new Event<>(UiState.loading(List.of())));
        executor.execute(() -> {
            UiState<List<PlaylistLink>> result;
            try {
                List<String> urls = remoteRepository.loadPlaylistSummaries().stream()
                        .map(summary -> summary.getRemotePlaylist().url()).toList();
                result = UiState.success(importers.fromText(urls));
            } catch (StorageException exception) {
                result = UiState.error(List.of(), exception.getMessage());
            }
            UiState<List<PlaylistLink>> completed = result;
            mainExecutor.execute(() -> {
                preparingSync = false;
                syncRequests.setValue(new Event<>(completed));
            });
        });
    }

    public void toggleSort() {
        ascending = !ascending;
        playlists.setValue(UiState.success(sorted(sourcePlaylists, ascending)));
    }

    /** Orders playlists by file name in the chosen direction, with local Favourites always first.
     * The given list is left unchanged.
     */
    static List<PlaylistSummary> sorted(List<PlaylistSummary> source, boolean ascending) {
        List<PlaylistSummary> sorted = new ArrayList<>(source);
        Comparator<PlaylistSummary> comparator =
                Comparator.comparing(PlaylistSummary::getFileName, String.CASE_INSENSITIVE_ORDER);
        sorted.sort(Comparator.comparing((PlaylistSummary playlist) -> !playlist.isFavourites())
                .thenComparing(ascending ? comparator : comparator.reversed()));
        return sorted;
    }

    @Override
    protected void onCleared() {
        executor.shutdownNow();
    }
}
