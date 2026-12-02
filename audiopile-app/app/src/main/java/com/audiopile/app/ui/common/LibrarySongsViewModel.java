package com.audiopile.app.ui.common;

import android.app.Application;
import android.content.ClipData;
import android.content.Intent;
import android.provider.DocumentsContract;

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
    }

    public LiveData<UiState<List<LibraryTrack>>> getTracks() {
        return tracks;
    }

    public LiveData<ArrayList<String>> getSelectedPaths() { return selectedPaths; }
    public LiveData<Event<UiState<FileActionResult>>> getFileActions() { return fileActions; }
    public String getQuery() { return songList.getQuery(); }
    public int getTotalCount() { return songList.getTotalCount(); }
    public ArrayList<String> selectedPaths() { return songList.getSelectedPaths(); }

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
     * Only the latest request may publish, using the latest search query.
     */
    public void load() {
        if (loading) return;
        long generation = ++loadGeneration;
        loading = true;
        loadError = null;
        publishTracks();
        executor.execute(() -> {
            try {
                List<LibraryTrack> cached = repository.getCachedLibraryTracks();
                long cachedArtworkGeneration = repository.getLibraryIndexGeneration();
                mainExecutor.execute(() -> ((AudiopileApplication) getApplication()).getSongArtwork()
                        .updateLibraryGeneration(cachedArtworkGeneration));
                if (!cached.isEmpty()) {
                    mainExecutor.execute(() -> {
                        if (generation != loadGeneration) return;
                        songList.setCachedTracks(cached);
                        publishTracks();
                    });
                }
                List<LibraryTrack> loaded = repository.loadLibraryTracks();
                long artworkGeneration = repository.getLibraryIndexGeneration();
                mainExecutor.execute(() -> {
                    if (generation != loadGeneration) return;
                    songList.setTracks(loaded);
                    selectedPaths.setValue(songList.getSelectedPaths());
                    loading = false;
                    ((AudiopileApplication) getApplication()).getSongArtwork()
                            .updateLibraryGeneration(artworkGeneration);
                    publishTracks();
                });
            } catch (StorageException exception) {
                mainExecutor.execute(() -> {
                    if (generation != loadGeneration) return;
                    loading = false;
                    loadError = exception.getMessage();
                    publishTracks();
                });
            }
        });
    }

    private void publishTracks() {
        List<LibraryTrack> visible = songList.getVisibleTracks();
        tracks.setValue(loading ? UiState.loading(visible) : loadError != null
                ? UiState.error(visible, loadError) : UiState.success(visible));
    }

    /** Resolve a song's content URI off-thread and grant its player temporary access.
     * A one-shot intent leaves default-player selection to Android.
     */
    public void play(LibraryTrack track) {
        performFileAction(track.getRelativePlaylistPath(), LocalSongMenu.Action.PLAY);
    }

    /** Resolve or delete a confined local file without blocking the current screen.
     * File deletion updates every local playlist and its reusable download records first.
     */
    public void performFileAction(String path, LocalSongMenu.Action action) {
        if (resolvingAudio) return;
        resolvingAudio = true;
        executor.execute(() -> {
            UiState<FileActionResult> result;
            try {
                Intent intent = null;
                if (action == LocalSongMenu.Action.DELETE) {
                    repository.deleteAudio(path);
                } else {
                    var location = repository.resolveAudio(path);
                    if (action == LocalSongMenu.Action.OPEN_FOLDER) {
                        intent = new Intent(Intent.ACTION_VIEW)
                                .setDataAndType(location.folderUri(), DocumentsContract.Document.MIME_TYPE_DIR)
                                .putExtra(DocumentsContract.EXTRA_INITIAL_URI, location.folderUri());
                    } else {
                        intent = action == LocalSongMenu.Action.SHARE
                                ? new Intent(Intent.ACTION_SEND).setType(location.mimeType())
                                        .putExtra(Intent.EXTRA_STREAM, location.audioUri())
                                : new Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(location.audioUri(), location.mimeType());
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
                    ((AudiopileApplication) getApplication()).getSongArtwork().invalidate();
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
