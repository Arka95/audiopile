package com.audiopile.app.ui.common;

import android.app.Application;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.jobs.ImportJobs;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads local playlist destinations and safely adds a captured library song off-thread. */
public final class AddToPlaylistViewModel extends AndroidViewModel {
    public record Selection(String root, String path, List<PlaylistSummary> playlists) {}

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<Event<UiState<Selection>>> choices = new MutableLiveData<>();
    private final MutableLiveData<Event<String>> messages = new MutableLiveData<>();
    private volatile boolean busy;

    public AddToPlaylistViewModel(@NonNull Application application) {
        super(application);
    }

    public LiveData<Event<UiState<Selection>>> choices() { return choices; }
    public LiveData<Event<String>> messages() { return messages; }

    /** Capture the song and load writable destinations without changing playback.
     * The selected library is rechecked under the same lock used by imports and Settings.
     */
    public void choose(String root, String path) {
        if (busy) return;
        busy = true;
        executor.execute(() -> {
            UiState<Selection> result;
            try {
                var playlists = inLibrary(root, () -> application().getPlaylistRepository().loadPlaylistSummaries());
                result = UiState.success(new Selection(root, path, List.copyOf(playlists)));
            } catch (StorageException failure) {
                result = UiState.error(null, failure.getMessage());
            }
            busy = false;
            choices.postValue(new Event<>(result));
        });
    }

    /** Append the captured song using the repository's existing deduplicating M3U writer.
     * A stale library, pending import or unavailable document fails without selecting another target.
     */
    public void add(Selection selection, PlaylistSummary playlist) {
        if (busy) return;
        busy = true;
        executor.execute(() -> {
            String message;
            try {
                inLibrary(selection.root(), () -> {
                    if (!ImportJobs.pendingSources(getApplication()).isEmpty()) {
                        throw new StorageException(getApplication().getString(R.string.configuration_locked));
                    }
                    return application().getPlaylistRepository().addTracks(
                            playlist.getDocumentUri(), List.of(selection.path()));
                });
                message = getApplication().getString(R.string.songs_added);
            } catch (StorageException failure) {
                message = failure.getMessage();
            }
            busy = false;
            messages.postValue(new Event<>(message));
        });
    }

    private <T> T inLibrary(String root, Operation<T> operation) throws StorageException {
        var lock = application().getLibraryConfigurationLock();
        if (!lock.tryLock()) throw new StorageException(getApplication().getString(R.string.configuration_locked));
        try {
            var current = new LibraryPreferences(getApplication()).getLibraryRoot();
            if (current == null || !current.toString().equals(root)) {
                throw new StorageException(getApplication().getString(R.string.playback_library_changed));
            }
            return operation.run();
        } catch (IOException | SecurityException failure) {
            throw new StorageException(getApplication().getString(R.string.storage_error), failure);
        } finally {
            lock.unlock();
        }
    }

    private AudiopileApplication application() { return getApplication(); }

    @Override protected void onCleared() {
        executor.shutdownNow();
    }

    private interface Operation<T> {
        T run() throws StorageException, IOException;
    }
}
