package com.audiopile.app.ui.common;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.PlaylistActions;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.core.model.PlaylistLink;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Runs playlist-level actions off-main and delivers one result across screen recreation. */
public final class PlaylistActionsViewModel extends AndroidViewModel {
    private final PlaylistActions actions;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<Event<UiState<PlaylistActions.Outcome>>> results = new MutableLiveData<>();
    private boolean busy;
    private PlaylistDocument renamedPlaylist;

    public PlaylistActionsViewModel(@NonNull Application application) {
        super(application);
        actions = ((AudiopileApplication) application).getPlaylistActions();
    }

    public LiveData<Event<UiState<PlaylistActions.Outcome>>> getResults() { return results; }
    public boolean isBusy() { return busy; }
    public PlaylistDocument getRenamedPlaylist() { return renamedPlaylist; }

    /** Capture one selected target, suppress repeated taps and execute the shared action service.
     * Completion is published on the main executor with lifecycle-consumable status.
     */
    public void perform(PlaylistActions.Action action, PlaylistActions.Target target) {
        runAction(() -> actions.perform(action, target));
    }

    /** Resolve pasted links and submit the appropriate jobs off the UI thread. */
    public void addOrSync(List<PlaylistLink> playlists) {
        runAction(() -> actions.addOrSync(playlists));
    }

    /** Capture the drag direction and serialize the merge with other playlist actions.
     * One-shot results survive activity recreation without repeating the mutation.
     */
    public void merge(PlaylistActions.Target source, PlaylistActions.Target target) {
        runAction(() -> actions.merge(source, target));
    }

    /** Rename off-main and preserve the cover under the resulting playlist name.
     * Retain the returned document so a recreated screen can follow a changed SAF URI.
     */
    public void rename(PlaylistActions.Target target, String originalName, String name) {
        String root = String.valueOf(new LibraryPreferences(getApplication()).getLibraryRoot());
        runAction(() -> {
            renamedPlaylist = actions.rename(target, name);
            PlaylistArtwork.rename(getApplication(), root, originalName, renamedPlaylist.getName());
            return PlaylistActions.Outcome.RENAMED;
        });
    }

    private void runAction(Operation operation) {
        if (busy) return;
        busy = true;
        results.setValue(new Event<>(UiState.loading(null)));
        executor.execute(() -> {
            UiState<PlaylistActions.Outcome> result;
            try {
                result = UiState.success(operation.run());
            } catch (StorageException exception) {
                result = UiState.error(null, exception.getMessage());
            }
            UiState<PlaylistActions.Outcome> completed = result;
            ContextCompat.getMainExecutor(getApplication()).execute(() -> {
                busy = false;
                results.setValue(new Event<>(completed));
            });
        });
    }

    public static int message(PlaylistActions.Outcome outcome) {
        return switch (outcome) {
            case DOWNLOAD_QUEUED -> R.string.playlist_download_queued;
            case SYNC_QUEUED -> R.string.playlist_sync_queued;
            case SYNC_ALREADY_ACTIVE -> R.string.playlist_sync_active;
            case DELETED -> R.string.playlist_deleted;
            case MERGED -> R.string.playlists_merged;
            case RENAMED -> R.string.playlist_renamed;
        };
    }

    private interface Operation {
        PlaylistActions.Outcome run() throws StorageException;
    }

    @Override protected void onCleared() {
        executor.shutdownNow();
    }
}
