package com.audiopile.app.ui.playlist;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.data.storage.RemotePlaylistRepository;
import com.audiopile.app.ui.common.Event;
import com.audiopile.app.ui.common.UiState;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class PlaylistViewModel extends AndroidViewModel {
    private final PlaylistRepository repository;
    private final RemotePlaylistRepository remoteRepository;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<UiState<PlaylistDocument>> playlist =
            new MutableLiveData<>(UiState.idle());
    private final MutableLiveData<Event<String>> messages = new MutableLiveData<>();
    private volatile String documentUri;

    public PlaylistViewModel(@NonNull Application application) {
        super(application);
        repository = ((AudiopileApplication) application).getPlaylistRepository();
        remoteRepository = ((AudiopileApplication) application).getRemotePlaylistRepository();
    }

    public LiveData<UiState<PlaylistDocument>> getPlaylist() {
        return playlist;
    }

    public LiveData<Event<String>> getMessages() {
        return messages;
    }

    public void load(String uri) {
        documentUri = uri;
        runMutation(() -> repository.loadPlaylist(uri), null);
    }

    public void loadRemote(String url) {
        documentUri = null;
        runMutation(() -> remoteRepository.loadPlaylist(url), null);
    }

    public void addTracks(List<String> paths) {
        if (documentUri == null || paths.isEmpty()) {
            return;
        }
        runEdit(() -> repository.addTracks(documentUri, paths), getApplication().getString(R.string.songs_added));
    }

    public void removeTrack(int index, String expectedPath) {
        if (documentUri == null) {
            return;
        }
        runEdit(
                () -> repository.removeTrack(documentUri, index, expectedPath),
                getApplication().getString(R.string.song_removed));
    }

    public void reorderTracks(List<PlaylistEntry> orderedEntries) {
        if (documentUri == null) {
            return;
        }
        runEdit(
                () -> repository.reorderTracks(documentUri, orderedEntries),
                "Playlist order saved");
    }

    private void runEdit(PlaylistOperation operation, String message) {
        runMutation(() -> {
            java.util.concurrent.locks.ReentrantLock lock =
                    ((AudiopileApplication) getApplication()).getLibraryConfigurationLock();
            if (!lock.tryLock()) {
                throw new StorageException("Finish or cancel downloads before editing playlists.");
            }
            try {
                return operation.execute();
            } finally {
                lock.unlock();
            }
        }, message);
    }

    private void runMutation(PlaylistOperation operation, String successMessage) {
        UiState<PlaylistDocument> current = playlist.getValue();
        PlaylistDocument currentData = current == null ? null : current.getData();
        playlist.setValue(UiState.loading(currentData));
        executor.execute(() -> {
            try {
                PlaylistDocument updated = operation.execute();
                if (documentUri != null) documentUri = updated.getDocumentUri();
                playlist.postValue(UiState.success(updated));
                if (successMessage != null) {
                    messages.postValue(new Event<>(successMessage));
                }
            } catch (StorageException exception) {
                playlist.postValue(UiState.error(currentData, exception.getMessage()));
            }
        });
    }

    @Override
    protected void onCleared() {
        executor.shutdownNow();
    }

    private interface PlaylistOperation {
        PlaylistDocument execute() throws StorageException;
    }
}
