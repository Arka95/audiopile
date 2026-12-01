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

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Runs playlist-level actions off-main and delivers one result across screen recreation. */
public final class PlaylistActionsViewModel extends AndroidViewModel {
    private final PlaylistActions actions;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<Event<UiState<PlaylistActions.Outcome>>> results = new MutableLiveData<>();
    private boolean busy;

    public PlaylistActionsViewModel(@NonNull Application application) {
        super(application);
        actions = ((AudiopileApplication) application).getPlaylistActions();
    }

    public LiveData<Event<UiState<PlaylistActions.Outcome>>> getResults() { return results; }
    public boolean isBusy() { return busy; }

    /** Capture one selected target, suppress repeated taps and execute the shared action service.
     * Completion is published on the main executor with lifecycle-consumable status.
     */
    public void perform(PlaylistActions.Action action, PlaylistActions.Target target) {
        if (busy) return;
        busy = true;
        results.setValue(new Event<>(UiState.loading(null)));
        executor.execute(() -> {
            UiState<PlaylistActions.Outcome> result;
            try {
                result = UiState.success(actions.perform(action, target));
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
            case SYNC_QUEUED -> R.string.playlist_sync_queued;
            case SYNC_ALREADY_ACTIVE -> R.string.playlist_sync_active;
            case DELETED -> R.string.playlist_deleted;
        };
    }

    @Override protected void onCleared() {
        executor.shutdownNow();
    }
}
