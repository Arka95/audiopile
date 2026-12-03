package com.audiopile.app.ui.playback;

import android.app.Application;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.ui.common.Event;

import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tracks whether the playing song is in the local Favourites playlist and toggles it off-thread.
 * Membership is read once per song path; toggles hold the library configuration lock.
 */
public final class FavouriteSongViewModel extends AndroidViewModel {
    private static final long RETRY_DELAY_MILLIS = 5_000;
    public record State(String root, String path, boolean favourite) {}

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final MutableLiveData<Event<String>> messages = new MutableLiveData<>();
    private volatile String checkedRoot;
    private volatile String checkedPath;
    private volatile String failedRoot;
    private volatile String failedPath;
    private volatile long retryAfter;

    public FavouriteSongViewModel(@NonNull Application application) {
        super(application);
    }

    public LiveData<State> state() { return state; }
    public LiveData<Event<String>> messages() { return messages; }

    /** Load favourite membership for a newly playing library song; repeated paths are ignored. */
    public void check(String root, String path) {
        if (Objects.equals(checkedRoot, root) && Objects.equals(checkedPath, path)) return;
        if (Objects.equals(failedRoot, root) && Objects.equals(failedPath, path)
                && SystemClock.elapsedRealtime() < retryAfter) {
            state.setValue(null);
            return;
        }
        checkedRoot = root;
        checkedPath = path;
        failedRoot = null;
        failedPath = null;
        state.setValue(null);
        if (path == null) return;
        executor.execute(() -> {
            try {
                boolean favourite = inLibrary(root, () -> repository().containsTrack(
                        com.audiopile.app.data.storage.PlaylistNames.FAVOURITES, path));
                post(root, path, favourite);
            } catch (StorageException ignored) {
                if (Objects.equals(checkedRoot, root) && Objects.equals(checkedPath, path)) {
                    checkedRoot = null;
                    checkedPath = null;
                    failedRoot = root;
                    failedPath = path;
                    retryAfter = SystemClock.elapsedRealtime() + RETRY_DELAY_MILLIS;
                    state.postValue(null);
                }
            }
        });
    }

    /** Add or remove the song from Favourites and publish the new state. */
    public void toggle(String root, String path) {
        if (path == null) return;
        executor.execute(() -> {
            try {
                boolean favourite = inLibrary(root, () -> repository().toggleFavourite(path));
                post(root, path, favourite);
                messages.postValue(new Event<>(getApplication().getString(
                        favourite ? R.string.added_to_favourites : R.string.removed_from_favourites)));
            } catch (StorageException failure) {
                messages.postValue(new Event<>(failure.getMessage()));
            }
        });
    }

    /** Recheck a song after another screen adds it to or removes it from Favourites. */
    public void refresh(String root, String path) {
        if (Objects.equals(checkedRoot, root) && Objects.equals(checkedPath, path)) {
            checkedRoot = null;
            checkedPath = null;
        }
        if (Objects.equals(failedRoot, root) && Objects.equals(failedPath, path)) {
            failedRoot = null;
            failedPath = null;
        }
        check(root, path);
    }

    private void post(String root, String path, boolean favourite) {
        if (Objects.equals(checkedRoot, root) && Objects.equals(checkedPath, path)) {
            state.postValue(new State(root, path, favourite));
        }
    }

    private <T> T inLibrary(String root, Operation<T> operation) throws StorageException {
        var lock = ((AudiopileApplication) getApplication()).getLibraryConfigurationLock();
        if (!lock.tryLock()) throw new StorageException(getApplication().getString(R.string.configuration_locked));
        try {
            var current = new LibraryPreferences(getApplication()).getLibraryRoot();
            if (current == null || !current.toString().equals(root)) {
                throw new StorageException(getApplication().getString(R.string.playback_library_changed));
            }
            return operation.run();
        } finally {
            lock.unlock();
        }
    }

    private com.audiopile.app.data.storage.PlaylistRepository repository() {
        return ((AudiopileApplication) getApplication()).getPlaylistRepository();
    }

    @Override protected void onCleared() {
        executor.shutdownNow();
    }

    private interface Operation<T> {
        T run() throws StorageException;
    }
}
