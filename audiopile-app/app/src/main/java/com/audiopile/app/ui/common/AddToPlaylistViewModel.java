package com.audiopile.app.ui.common;

import android.app.Application;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.core.library.PlaylistNames;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.jobs.ImportJobs;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads local playlist destinations and safely adds a captured library track off-thread. */
public final class AddToPlaylistViewModel extends AndroidViewModel {
    public record Selection(String root, String path, List<PlaylistSummary> playlists) {}
    public record Added(String root, String path, String previousDocumentUri, PlaylistSummary playlist) {}

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final MutableLiveData<Event<UiState<Selection>>> choices = new MutableLiveData<>();
    private final MutableLiveData<Event<String>> messages = new MutableLiveData<>();
    private final MutableLiveData<Event<PlaylistSummary>> created = new MutableLiveData<>();
    private final MutableLiveData<Event<Added>> added = new MutableLiveData<>();
    private volatile boolean busy;

    public AddToPlaylistViewModel(@NonNull Application application) {
        super(application);
    }

    public LiveData<Event<UiState<Selection>>> choices() { return choices; }
    public LiveData<Event<String>> messages() { return messages; }
    public LiveData<Event<PlaylistSummary>> created() { return created; }
    public LiveData<Event<Added>> added() { return added; }

    /** Capture the track and load writable destinations without changing playback.
     * The selected library is rechecked under the same lock used by imports and Settings.
     */
    public void choose(String root, String path) {
        if (busy) return;
        busy = true;
        executor.execute(() -> {
            UiState<Selection> result;
            try {
                var playlists = new java.util.ArrayList<>(application().getLibraryAccess().run(root,
                        () -> application().getPlaylistRepository().loadPlaylistSummaries()));
                playlists.sort(java.util.Comparator.comparing(
                        playlist -> !playlist.getName().equalsIgnoreCase(PlaylistNames.FAVOURITES)));
                result = UiState.success(new Selection(root, path, List.copyOf(playlists)));
            } catch (StorageException failure) {
                result = UiState.error(null, failure.getMessage());
            }
            busy = false;
            choices.postValue(new Event<>(result));
        });
    }

    /** Append the captured track using the repository's existing deduplicating M3U writer.
     * A stale library, pending import or unavailable document fails without selecting another target.
     */
    public void add(Selection selection, PlaylistSummary playlist) {
        if (busy) return;
        busy = true;
        executor.execute(() -> {
            String message;
            try {
                PlaylistSummary updated = application().getLibraryAccess().run(selection.root(), () -> {
                    if (!ImportJobs.pendingSources(getApplication()).isEmpty()) {
                        throw new StorageException(getApplication().getString(R.string.configuration_locked));
                    }
                    var document = application().getPlaylistRepository().addTracks(
                            playlist.getDocumentUri(), List.of(selection.path()));
                    return new PlaylistSummary(playlist.getName(), playlist.getFileName(),
                            document.getDocumentUri(), document.getEntries().size(), System.currentTimeMillis());
                });
                added.postValue(new Event<>(new Added(selection.root(), selection.path(),
                        playlist.getDocumentUri(), updated)));
                message = getApplication().getString(R.string.track_added_to_named_playlist, playlist.getName());
            } catch (StorageException failure) {
                message = failure.getMessage();
            }
            busy = false;
            messages.postValue(new Event<>(message));
        });
    }

    /** Create an empty local playlist and, when a track was captured, add it straight away.
     * Uses the selected track's library root, or the current root for standalone creation.
     */
    public void createPlaylist(String name, @Nullable Selection selection) {
        if (busy) return;
        busy = true;
        Uri current = new LibraryPreferences(getApplication()).getLibraryRoot();
        String root = selection != null ? selection.root() : current == null ? "" : current.toString();
        executor.execute(() -> {
            String message;
            try {
                PlaylistSummary playlist = application().getLibraryAccess().run(root, () -> {
                    var repository = application().getPlaylistRepository();
                    var summary = repository.createPlaylist(name);
                    if (selection == null) return summary;
                    var document = repository.addTracks(summary.getDocumentUri(), List.of(selection.path()));
                    return new PlaylistSummary(summary.getName(), summary.getFileName(),
                            document.getDocumentUri(), document.getEntries().size(), System.currentTimeMillis());
                });
                message = getApplication().getString(selection == null ? R.string.playlist_created
                        : R.string.track_added_to_named_playlist, playlist.getName());
                created.postValue(new Event<>(playlist));
            } catch (StorageException failure) {
                message = failure.getMessage();
            }
            busy = false;
            messages.postValue(new Event<>(message));
        });
    }

    private AudiopileApplication application() { return getApplication(); }

    @Override protected void onCleared() {
        executor.shutdownNow();
    }

}
