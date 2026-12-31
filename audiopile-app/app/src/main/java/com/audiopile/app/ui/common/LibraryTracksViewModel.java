package com.audiopile.app.ui.common;

import android.app.Application;
import android.content.ClipData;
import android.content.Intent;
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
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Loads library tracks off-thread and retains each screen's search and selection state. */
public final class LibraryTracksViewModel extends AndroidViewModel {
    private final PlaylistRepository repository;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Executor mainExecutor;
    private final SavedStateHandle savedState;
    private final LibraryTrackList trackList;
    private final MutableLiveData<UiState<List<LibraryTrack>>> tracks =
            new MutableLiveData<>(UiState.idle());
    private final MutableLiveData<ArrayList<String>> selectedPaths;
    /** A finished file action: the intent to open, if any, and the ID of the background job it queued, if any. */
    public record FileActionResult(LocalAudioMenu.Action action, Intent intent, UUID job) {}
    private final MutableLiveData<Event<UiState<FileActionResult>>> fileActions = new MutableLiveData<>();
    private boolean loading;
    private boolean reloadRequested;
    private boolean resolvingAudio;
    private String loadError;
    private long loadGeneration;

    public LibraryTracksViewModel(@NonNull Application application, SavedStateHandle savedState) {
        super(application);
        repository = ((AudiopileApplication) application).getPlaylistRepository();
        mainExecutor = ContextCompat.getMainExecutor(application);
        this.savedState = savedState;
        selectedPaths = savedState.getLiveData("selected_paths", new ArrayList<>());
        trackList = new LibraryTrackList(savedState.get("query") == null ? "" : savedState.get("query"),
                selectedPaths.getValue());
        String folder = savedState.get("folder_path");
        if (folder != null) trackList.setFolder(folder);
        String kind = savedState.get("group_kind");
        if (kind != null) {
            String name = savedState.get("group_name");
            trackList.setGrouping(LibraryGroups.Kind.valueOf(kind), name == null ? null
                    : new LibraryGroups.Key(name, savedState.get("group_artist")));
        }
    }

    public LiveData<UiState<List<LibraryTrack>>> getTracks() {
        return tracks;
    }

    public LiveData<ArrayList<String>> getSelectedPaths() { return selectedPaths; }
    public LiveData<Event<UiState<FileActionResult>>> getFileActions() { return fileActions; }
    public String getQuery() { return trackList.getQuery(); }
    public int getTotalCount() { return trackList.getTotalCount(); }
    public ArrayList<String> selectedPaths() { return trackList.getSelectedPaths(); }
    public boolean isFolderBrowsing() { return trackList.getFolderPath() != null; }
    public String getFolderPath() { return trackList.getFolderPath(); }
    public List<LibraryTrackList.Folder> getFolders() { return trackList.getFolders(); }
    public LibraryGroups.Kind getGroupKind() { return trackList.getGroupKind(); }
    public LibraryGroups.Key getSelectedGroup() { return trackList.getSelectedGroup(); }
    public List<LibraryGroups.Group> getGroups() { return trackList.getGroups(); }
    public String getGroupName() { return trackList.getGroupName(); }

    /** Switch between the metadata index and a selected group's tracks.
     * Persist identity rather than row positions and clear the previous level's search.
     */
    public void browseGroups(LibraryGroups.Kind kind, LibraryGroups.Key selected) {
        trackList.setGrouping(kind, selected);
        trackList.setQuery("");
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
        trackList.setFolder(path);
        trackList.setQuery("");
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
        trackList.setQuery(query);
        savedState.set("query", query);
        publishTracks();
    }

    public void toggleSelection(LibraryTrack track) {
        trackList.toggleSelection(track.getRelativePlaylistPath());
        selectedPaths.setValue(trackList.getSelectedPaths());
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
                mainExecutor.execute(() -> ((AudiopileApplication) getApplication()).getTrackCoverArt()
                        .updateLibraryGeneration(cachedCoverArtGeneration));
                if (!cached.isEmpty()) {
                    mainExecutor.execute(() -> {
                        if (generation != loadGeneration) return;
                        trackList.setCachedTracks(cached);
                        publishTracks();
                    });
                }
                List<LibraryTrack> loaded = repository.loadLibraryTracks();
                long coverArtGeneration = repository.getLibraryIndexGeneration();
                mainExecutor.execute(() -> {
                    if (generation != loadGeneration) return;
                    trackList.setTracks(loaded);
                    selectedPaths.setValue(trackList.getSelectedPaths());
                    loading = false;
                    ((AudiopileApplication) getApplication()).getTrackCoverArt()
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
        List<LibraryTrack> visible = trackList.getVisibleTracks();
        tracks.setValue(loading ? UiState.loading(visible) : loadError != null
                ? UiState.error(visible, loadError) : UiState.success(visible));
    }

    /** Play the selected occurrence using the displayed library results as the native queue.
     * The playback service retains the queue independently of this screen's lifecycle.
     */
    public void play(LibraryTrack track) {
        ((AudiopileApplication) getApplication()).getPlayback().play(
                com.audiopile.app.playback.PlaybackQueue.library(trackList.getVisibleTracks(), track));
    }

    /** Append a library track to the shared playback queue without replacing the active track. */
    public boolean addToQueue(LibraryTrack track) {
        return ((AudiopileApplication) getApplication()).getPlayback().addToQueue(
                new com.audiopile.app.playback.PlaybackQueue.Track(track.getRelativePlaylistPath(),
                        track.getTitle(), track.getArtist()));
    }

    /** Resolve or delete a confined local file without blocking the current screen.
     * File deletion updates every local playlist and its reusable download records first.
     */
    public void performFileAction(String path, LocalAudioMenu.Action action) {
        performFileAction(path, action, null);
    }

    /** Resolve a player action against its captured library rather than a newer selection.
     * Existing track-list callers continue using the currently selected library.
     */
    public void performFileAction(String path, LocalAudioMenu.Action action, String expectedRoot) {
        performFileAction(path, action, expectedRoot, true);
    }

    /** Carry the deletion confirmation's blacklist choice through the shared background file action.
     * Playback and library-root checks remain identical for all entry points.
     */
    public void performFileAction(String path, LocalAudioMenu.Action action, String expectedRoot, boolean blacklist) {
        if (action == LocalAudioMenu.Action.PLAY) {
            for (LibraryTrack track : trackList.getVisibleTracks()) {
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
                UUID job = null;
                if (expectedRoot != null && !expectedRoot.equals(String.valueOf(
                        new LibraryPreferences(getApplication()).getLibraryRoot()))) {
                    throw new StorageException(getApplication().getString(com.audiopile.app.R.string.playback_library_changed));
                }
                if (action == LocalAudioMenu.Action.DELETE) {
                    repository.deleteAudio(path, blacklist);
                } else if (action == LocalAudioMenu.Action.FILL_DETAILS) {
                    job = com.audiopile.app.jobs.FillDetailsJobs.audio(getApplication(), expectedRoot != null
                            ? expectedRoot
                            : String.valueOf(new LibraryPreferences(getApplication()).getLibraryRoot()), path);
                } else {
                    var location = expectedRoot == null ? repository.resolveAudio(path)
                            : repository.resolveAudio(Uri.parse(expectedRoot), path);
                    intent = action == LocalAudioMenu.Action.OPEN_PLAYER
                            ? new Intent(Intent.ACTION_VIEW).setDataAndType(location.audioUri(), location.mimeType())
                            : new Intent(Intent.ACTION_SEND).setType(location.mimeType())
                                    .putExtra(Intent.EXTRA_STREAM, location.audioUri());
                    intent.setClipData(ClipData.newRawUri("Audio", location.audioUri()));
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    if (action == LocalAudioMenu.Action.SHARE) {
                        intent = Intent.createChooser(intent, getApplication().getString(com.audiopile.app.R.string.share_audio));
                    }
                }
                result = UiState.success(new FileActionResult(action, intent, job));
            } catch (StorageException exception) {
                result = UiState.error(null, exception.getMessage());
            }
            UiState<FileActionResult> completed = result;
            mainExecutor.execute(() -> {
                resolvingAudio = false;
                if (completed.getStatus() == UiState.Status.SUCCESS
                        && action == LocalAudioMenu.Action.DELETE) {
                    var application = (AudiopileApplication) getApplication();
                    application.getTrackCoverArt().invalidate();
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
