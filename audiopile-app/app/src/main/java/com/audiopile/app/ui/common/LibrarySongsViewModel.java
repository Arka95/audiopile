package com.audiopile.app.ui.common;

import android.app.Application;
import android.content.ClipData;
import android.content.Intent;
import android.provider.DocumentsContract;
import android.net.Uri;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.StorageException;
import com.audiopile.app.data.storage.LibraryPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads library songs off-thread and retains each screen's search and selection state. */
public final class LibrarySongsViewModel extends AndroidViewModel {
    private final PlaylistRepository repository;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Executor mainExecutor;
    private final SavedStateHandle savedState;
    private final LibrarySongList songList;
    private final MutableLiveData<UiState<List<LibraryTrack>>> tracks =
            new MutableLiveData<>(UiState.idle());
    private final MutableLiveData<ArrayList<String>> selectedPaths;
    public record FileActionResult(LocalSongMenu.Action action, Intent intent) {}
    private final MutableLiveData<Event<UiState<FileActionResult>>> fileActions = new MutableLiveData<>();
    private boolean loading;
    private boolean reloadRequested;
    private boolean resolvingAudio;
    private String loadError;
    private long loadGeneration;

    public LibrarySongsViewModel(@NonNull Application application, SavedStateHandle savedState) {
        super(application);
        repository = ((AudiopileApplication) application).getPlaylistRepository();
        mainExecutor = ContextCompat.getMainExecutor(application);
        this.savedState = savedState;
        selectedPaths = savedState.getLiveData("selected_paths", new ArrayList<>());
        songList = new LibrarySongList(savedState.get("query") == null ? "" : savedState.get("query"),
                selectedPaths.getValue());
        String folder = savedState.get("folder_path");
        if (folder != null) songList.setFolder(folder);
        String kind = savedState.get("group_kind");
        if (kind != null) {
            String name = savedState.get("group_name");
            songList.setGrouping(LibraryGroups.Kind.valueOf(kind), name == null ? null
                    : new LibraryGroups.Key(name, savedState.get("group_artist")));
        }
    }

    public LiveData<UiState<List<LibraryTrack>>> getTracks() {
        return tracks;
    }

    public LiveData<ArrayList<String>> getSelectedPaths() { return selectedPaths; }
    public LiveData<Event<UiState<FileActionResult>>> getFileActions() { return fileActions; }
    public String getQuery() { return songList.getQuery(); }
    public int getTotalCount() { return songList.getTotalCount(); }
    public ArrayList<String> selectedPaths() { return songList.getSelectedPaths(); }
    public boolean isFolderBrowsing() { return songList.getFolderPath() != null; }
    public String getFolderPath() { return songList.getFolderPath(); }
    public List<LibrarySongList.Folder> getFolders() { return songList.getFolders(); }
    public LibraryGroups.Kind getGroupKind() { return songList.getGroupKind(); }
    public LibraryGroups.Key getSelectedGroup() { return songList.getSelectedGroup(); }
    public List<LibraryGroups.Group> getGroups() { return songList.getGroups(); }
    public String getGroupName() { return songList.getGroupName(); }

    /** Switch between the metadata index and a selected group's songs.
     * Persist identity rather than row positions and clear the previous level's search.
     */
    public void browseGroups(LibraryGroups.Kind kind, LibraryGroups.Key selected) {
        songList.setGrouping(kind, selected);
        songList.setQuery("");
        savedState.set("group_kind", kind.name());
        savedState.set("group_name", selected == null ? null : selected.name());
        savedState.set("group_artist", selected == null ? null : selected.albumArtist());
        savedState.set("query", "");
        publishTracks();
    }

    /** Enter a music directory and reset its local search.
     * The saved path restores the same directory after recreation.
     */
    public void openFolder(String path) {
        songList.setFolder(path);
        songList.setQuery("");
        savedState.set("folder_path", path);
        savedState.set("query", "");
        publishTracks();
    }

    /** Move to the parent directory without leaving Music.
     * Returning false lets the activity handle Back at the browser root.
     */
    public boolean goUpFolder() {
        String path = getFolderPath();
        if (path == null || path.equals("Music")) return false;
        openFolder(path.substring(0, path.lastIndexOf('/')));
        return true;
    }

    public void setQuery(String query) {
        songList.setQuery(query);
        savedState.set("query", query);
        publishTracks();
    }

    public void toggleSelection(LibraryTrack track) {
        songList.toggleSelection(track.getRelativePlaylistPath());
        selectedPaths.setValue(songList.getSelectedPaths());
    }

    /** Load a complete file-backed snapshot without blocking UI interaction.
     * Only the latest request may publish; a request during a scan reruns once it finishes.
     */
    public void load() {
        if (loading) {
            reloadRequested = true;
            return;
        }
        long generation = ++loadGeneration;
        loading = true;
        loadError = null;
        publishTracks();
        executor.execute(() -> {
            try {
                List<LibraryTrack> cached = repository.getCachedLibraryTracks();
                long cachedCoverArtGeneration = repository.getLibraryIndexGeneration();
                mainExecutor.execute(() -> ((AudiopileApplication) getApplication()).getSongCoverArt()
                        .updateLibraryGeneration(cachedCoverArtGeneration));
                if (!cached.isEmpty()) {
                    mainExecutor.execute(() -> {
                        if (generation != loadGeneration) return;
                        songList.setCachedTracks(cached);
                        publishTracks();
                    });
                }
                List<LibraryTrack> loaded = repository.loadLibraryTracks();
                long coverArtGeneration = repository.getLibraryIndexGeneration();
                mainExecutor.execute(() -> {
                    if (generation != loadGeneration) return;
                    songList.setTracks(loaded);
                    selectedPaths.setValue(songList.getSelectedPaths());
                    loading = false;
                    ((AudiopileApplication) getApplication()).getSongCoverArt()
                            .updateLibraryGeneration(coverArtGeneration);
                    publishTracks();
                    reloadIfRequested();
                });
            } catch (StorageException exception) {
                mainExecutor.execute(() -> {
                    if (generation != loadGeneration) return;
                    loading = false;
                    loadError = exception.getMessage();
                    publishTracks();
                    reloadIfRequested();
                });
            }
        });
    }

    private void reloadIfRequested() {
        if (!reloadRequested) return;
        reloadRequested = false;
        load();
    }

    private void publishTracks() {
        List<LibraryTrack> visible = songList.getVisibleTracks();
        tracks.setValue(loading ? UiState.loading(visible) : loadError != null
                ? UiState.error(visible, loadError) : UiState.success(visible));
    }

    /** Play the selected occurrence using the displayed library results as the native queue.
     * The playback service retains the queue independently of this screen's lifecycle.
     */
    public void play(LibraryTrack track) {
        ((AudiopileApplication) getApplication()).getPlayback().play(
                com.audiopile.app.playback.PlaybackQueue.library(songList.getVisibleTracks(), track));
    }

    /** Append a library song to the shared playback queue without replacing the active track. */
    public boolean addToQueue(LibraryTrack track) {
        return ((AudiopileApplication) getApplication()).getPlayback().addToQueue(
                new com.audiopile.app.playback.PlaybackQueue.Track(track.getRelativePlaylistPath(),
                        track.getTitle(), track.getArtist()));
    }

    /** Resolve or delete a confined local file without blocking the current screen.
     * File deletion updates every local playlist and its reusable download records first.
     */
    public void performFileAction(String path, LocalSongMenu.Action action) {
        performFileAction(path, action, null);
    }

    /** Resolve a player action against its captured library rather than a newer selection.
     * Existing song-list callers continue using the currently selected library.
     */
    public void performFileAction(String path, LocalSongMenu.Action action, String expectedRoot) {
        performFileAction(path, action, expectedRoot, true);
    }

    /** Carry the deletion confirmation's blacklist choice through the shared background file action.
     * Playback and library-root checks remain identical for all entry points.
     */
    public void performFileAction(String path, LocalSongMenu.Action action, String expectedRoot, boolean blacklist) {
        if (action == LocalSongMenu.Action.PLAY) {
            for (LibraryTrack track : songList.getVisibleTracks()) {
                if (track.getRelativePlaylistPath().equals(path)) {
                    play(track);
                    return;
                }
            }
            ((AudiopileApplication) getApplication()).getPlayback().play(
                    com.audiopile.app.playback.PlaybackQueue.playlist(
                            List.of(com.audiopile.core.model.PlaylistEntry.fromPath(path)), 0));
            return;
        }
        if (resolvingAudio) return;
        resolvingAudio = true;
        executor.execute(() -> {
            UiState<FileActionResult> result;
            try {
                Intent intent = null;
                if (expectedRoot != null && !expectedRoot.equals(String.valueOf(
                        new LibraryPreferences(getApplication()).getLibraryRoot()))) {
                    throw new StorageException(getApplication().getString(com.audiopile.app.R.string.playback_library_changed));
                }
                if (action == LocalSongMenu.Action.DELETE) {
                    repository.deleteAudio(path, blacklist);
                } else {
                    var location = expectedRoot == null ? repository.resolveAudio(path)
                            : repository.resolveAudio(Uri.parse(expectedRoot), path);
                    if (action == LocalSongMenu.Action.OPEN_FOLDER) {
                        intent = new Intent(Intent.ACTION_VIEW)
                                .setDataAndType(location.folderUri(), DocumentsContract.Document.MIME_TYPE_DIR)
                                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, location.folderUri());
                    } else {
                        intent = action == LocalSongMenu.Action.OPEN_PLAYER
                                ? new Intent(Intent.ACTION_VIEW).setDataAndType(location.audioUri(), location.mimeType())
                                : new Intent(Intent.ACTION_SEND).setType(location.mimeType())
                                        .putExtra(Intent.EXTRA_STREAM, location.audioUri());
                        intent.setClipData(ClipData.newRawUri("Audio", location.audioUri()));
                    }
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    if (action == LocalSongMenu.Action.SHARE) {
                        intent = Intent.createChooser(intent, getApplication().getString(com.audiopile.app.R.string.share_song));
                    }
                }
                result = UiState.success(new FileActionResult(action, intent));
            } catch (StorageException exception) {
                result = UiState.error(null, exception.getMessage());
            }
            UiState<FileActionResult> completed = result;
            mainExecutor.execute(() -> {
                resolvingAudio = false;
                if (completed.getStatus() == UiState.Status.SUCCESS
                        && action == LocalSongMenu.Action.DELETE) {
                    var application = (AudiopileApplication) getApplication();
                    application.getSongCoverArt().invalidate();
                    Uri selected = new LibraryPreferences(application).getLibraryRoot();
                    String root = expectedRoot != null ? expectedRoot
                            : selected == null ? null : selected.toString();
                    if (root != null) application.getPlayback().removeFromQueue(root, path);
                }
                fileActions.setValue(new Event<>(completed));
            });
        });
    }

    @Override
    protected void onCleared() {
        ++loadGeneration;
        executor.shutdownNow();
    }
}
