package com.audiopile.app.ui.home;

import android.app.Application;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.ui.common.UiState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainViewModel extends AndroidViewModel {
    private final PlaylistRepository repository;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<UiState<List<PlaylistSummary>>> playlists =
            new MutableLiveData<>(UiState.idle());
    private volatile List<PlaylistSummary> sourcePlaylists = List.of();
    private volatile boolean ascending = true;
    private final MutableLiveData<UiState<Boolean>> settings = new MutableLiveData<>(UiState.idle());
    private volatile boolean changingSettings;

    public LiveData<UiState<Boolean>> getSettings() { return settings; }
    public boolean isChangingSettings() { return changingSettings; }

    public void changeBackend(com.audiopile.app.data.catalog.CatalogStores.Backend backend) {
        if (changingSettings) return;
        changingSettings = true;
        settings.setValue(UiState.loading(null));
        executor.execute(() -> {
            AudiopileApplication app = getApplication();
            java.util.concurrent.locks.ReentrantLock lock = app.getLibraryConfigurationLock();
            boolean acquired = lock.tryLock();
            try {
                if (!acquired) throw new java.io.IOException("Downloads are active.");
                com.audiopile.app.data.storage.LibraryPreferences preferences =
                        new com.audiopile.app.data.storage.LibraryPreferences(app);
                if (preferences.getLibraryRoot() != null) {
                    com.audiopile.app.data.catalog.CatalogStores.migrate(app, preferences.getLibraryRoot(),
                            preferences.getBackend(), backend);
                }
                preferences.setBackend(backend);
                settings.postValue(UiState.success(true));
            } catch (Exception exception) {
                settings.postValue(UiState.error(null, "migration_failed"));
            } finally {
                if (acquired) lock.unlock();
                changingSettings = false;
            }
        });
    }

    public MainViewModel(@NonNull Application application) {
        super(application);
        repository = ((AudiopileApplication) application).getPlaylistRepository();
    }

    public LiveData<UiState<List<PlaylistSummary>>> getPlaylists() {
        return playlists;
    }

    public boolean isConfigured() {
        return repository.isConfigured();
    }

    public String getLibraryDisplayName() {
        return repository.getLibraryDisplayName();
    }

    public boolean isAscending() {
        return ascending;
    }

    public void configureDirectory(Uri uri) {
        repository.setLibraryRoot(uri);
        refresh();
    }

    public void refresh() {
        UiState<List<PlaylistSummary>> current = playlists.getValue();
        List<PlaylistSummary> currentData = current == null ? null : current.getData();
        playlists.setValue(UiState.loading(currentData));
        executor.execute(() -> {
            try {
                sourcePlaylists = repository.loadPlaylistSummaries();
                playlists.postValue(UiState.success(sortedPlaylists()));
            } catch (StorageException exception) {
                playlists.postValue(UiState.error(currentData, exception.getMessage()));
            }
        });
    }

    public void toggleSort() {
        ascending = !ascending;
        playlists.setValue(UiState.success(sortedPlaylists()));
    }

    private List<PlaylistSummary> sortedPlaylists() {
        List<PlaylistSummary> sorted = new ArrayList<>(sourcePlaylists);
        Comparator<PlaylistSummary> comparator =
                Comparator.comparing(PlaylistSummary::getFileName, String.CASE_INSENSITIVE_ORDER);
        sorted.sort(ascending ? comparator : comparator.reversed());
        return sorted;
    }

    @Override
    protected void onCleared() {
        executor.shutdownNow();
    }
}
