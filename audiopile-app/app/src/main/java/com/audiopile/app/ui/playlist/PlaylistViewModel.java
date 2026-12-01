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
    public enum FileAction { SHARE, OPEN_FOLDER }
    public record ResolvedFileAction(FileAction action, PlaylistRepository.AudioLocation location) {}
    private final PlaylistRepository repository;
    private final RemotePlaylistRepository remoteRepository;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<UiState<PlaylistDocument>> playlist =
            new MutableLiveData<>(UiState.idle());
    private final MutableLiveData<Event<String>> messages = new MutableLiveData<>();
    private final MutableLiveData<Event<ResolvedFileAction>> fileActions = new MutableLiveData<>();
    private String documentUri;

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

    public LiveData<Event<ResolvedFileAction>> getFileActions() { return fileActions; }

    /** Resolve selected audio off the main thread and deliver one lifecycle-observed UI action.
     * Missing or inaccessible files produce a safe message without changing playlist membership.
     */
    public void requestFileAction(PlaylistEntry entry, FileAction action) {
        executor.execute(() -> {
            try {
                fileActions.postValue(new Event<>(new ResolvedFileAction(
                        action, repository.resolveAudio(entry.getPath()))));
            } catch (StorageException exception) {
                messages.postValue(new Event<>(exception.getMessage()));
            }
        });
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
        runMutation(() -> repository.addTracks(documentUri, paths), getApplication().getString(R.string.songs_added));
    }

    public void removeTrack(int index, String expectedPath) {
        if (documentUri == null) {
            return;
        }
        runMutation(
                () -> repository.removeTrack(documentUri, index, expectedPath),
                getApplication().getString(R.string.song_removed));
    }

    public void reorderTracks(List<PlaylistEntry> orderedEntries) {
        if (documentUri == null) {
            return;
        }
        runMutation(
                () -> repository.reorderTracks(documentUri, orderedEntries),
                "Playlist order saved");
    }

    private void runMutation(PlaylistOperation operation, String successMessage) {
        UiState<PlaylistDocument> current = playlist.getValue();
        PlaylistDocument currentData = current == null ? null : current.getData();
        playlist.setValue(UiState.loading(currentData));
        executor.execute(() -> {
            try {
                PlaylistDocument updated = operation.execute();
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
