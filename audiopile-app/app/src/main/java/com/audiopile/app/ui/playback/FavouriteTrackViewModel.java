package com.audiopile.app.ui.playback;

import android.app.Application;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.ui.common.Event;

import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Tracks whether the playing track is in the local Favourites playlist and toggles it off-thread.
 * Membership is read once per track path; toggles hold the library configuration lock.
 */
public final class FavouriteTrackViewModel extends AndroidViewModel {
    private static final long RETRY_DELAY_MILLIS = 5_000;
    public record State(String root, String path, boolean favourite) {}

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Executor mainExecutor;
    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final MutableLiveData<Event<String>> messages = new MutableLiveData<>();
    private final FavouriteRequestTracker requests = new FavouriteRequestTracker();

    public FavouriteTrackViewModel(@NonNull Application application) {
        super(application);
        mainExecutor = ContextCompat.getMainExecutor(application);
    }

    public LiveData<State> state() { return state; }
    public LiveData<Event<String>> messages() { return messages; }

    /** Load favourite membership for a newly playing library track; repeated paths are ignored. */
    public void check(String root, String path) {
        if (requests.select(root, path)) state.setValue(null);
        FavouriteRequestTracker.Request request = requests.beginLookup(SystemClock.elapsedRealtime());
        if (request == null) return;
        executor.execute(() -> {
            try {
                boolean favourite = application().getLibraryAccess().run(root, () -> repository().containsTrack(
                        com.audiopile.core.library.PlaylistNames.FAVOURITES, path));
                mainExecutor.execute(() -> {
                    if (requests.complete(request)) state.setValue(new State(root, path, favourite));
                });
            } catch (StorageException ignored) {
                mainExecutor.execute(() -> {
                    if (requests.fail(request, SystemClock.elapsedRealtime(), RETRY_DELAY_MILLIS)) {
                        state.setValue(null);
                    }
                });
            }
        });
    }

    /** Add or remove the track from Favourites and publish the new state. */
    public void toggle(String root, String path) {
        State current = state.getValue();
        if (current == null || !Objects.equals(current.root(), root) || !Objects.equals(current.path(), path)) return;
        FavouriteRequestTracker.Request request = requests.beginToggle(root, path);
        if (request == null) return;
        state.setValue(null);
        executor.execute(() -> {
            try {
                boolean favourite = application().getLibraryAccess().run(root, () -> repository().toggleFavourite(path));
                mainExecutor.execute(() -> {
                    if (requests.complete(request)) state.setValue(new State(root, path, favourite));
                    messages.setValue(new Event<>(getApplication().getString(
                            favourite ? R.string.added_to_favourites : R.string.removed_from_favourites)));
                });
            } catch (StorageException failure) {
                mainExecutor.execute(() -> {
                    if (requests.fail(request, SystemClock.elapsedRealtime(), RETRY_DELAY_MILLIS)) {
                        state.setValue(null);
                    }
                    messages.setValue(new Event<>(failure.getMessage()));
                });
            }
        });
    }

    /** Recheck a track after another screen adds it to or removes it from Favourites. */
    public void refresh(String root, String path) {
        if (requests.refresh(root, path)) state.setValue(null);
        check(root, path);
    }

    private AudiopileApplication application() { return getApplication(); }
    private com.audiopile.app.data.storage.PlaylistRepository repository() {
        return application().getPlaylistRepository();
    }

    @Override protected void onCleared() {
        requests.select(null, null);
        executor.shutdownNow();
    }
}
