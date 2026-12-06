package com.audiopile.app.ui.common;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.lifecycle.LifecycleOwner;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.databinding.ContentLibrarySongsBinding;
import com.audiopile.app.playback.PlaybackObserver;
import com.google.android.material.snackbar.Snackbar;

import java.util.List;
import java.util.function.Consumer;

/** Binds the themed song search, results and empty states shared by both library screens. */
public final class LibrarySongsContent {
    private LibrarySongsContent() {}

    /** Scroll the All Songs list to its playing row when the persistent mini-player is used. */
    public static void focusPlayingSong(ContentLibrarySongsBinding binding) {
        if (binding.songList.getTag(R.id.song_list) instanceof Runnable jump) jump.run();
    }

    /** Connect shared content to the screen-scoped library model and row action.
     * Search changes filter locally while selection remains independent of visible results.
     */
    public static void bind(ContentLibrarySongsBinding binding, LifecycleOwner owner,
                            LibrarySongsViewModel model, boolean selectable,
                            Consumer<LibraryTrack> onClick) {
        bind(binding, owner, model, selectable, onClick, null);
    }

    /** Bind with optional playlist action to launch the destination sheet.
     * The playing song's row is outlined while the screen is started.
     */
    public static void bind(ContentLibrarySongsBinding binding, LifecycleOwner owner,
                            LibrarySongsViewModel model, boolean selectable,
                            Consumer<LibraryTrack> onClick, @Nullable Consumer<LibraryTrack> addToPlaylist) {
        LocalSongMenu.Scope menuScope = addToPlaylist == null
                ? LocalSongMenu.Scope.PICKER : LocalSongMenu.Scope.LIBRARY;
        LibraryTrackAdapter adapter = new LibraryTrackAdapter(selectable, menuScope, onClick,
                (track, action) -> {
                    if (action == LocalSongMenu.Action.ADD_TO_QUEUE) {
                        if (model.addToQueue(track)) {
                            Snackbar.make(binding.getRoot(), R.string.song_added_to_queue, Snackbar.LENGTH_SHORT).show();
                        }
                    } else if (action == LocalSongMenu.Action.ADD_TO_PLAYLIST && addToPlaylist != null) {
                        addToPlaylist.accept(track);
                    } else {
                        SongFileActions.request(binding.getRoot().getContext(), model,
                                action, track.getRelativePlaylistPath(), track.getDisplayName());
                    }
                });
        LinearLayoutManager layout = new LinearLayoutManager(binding.getRoot().getContext());
        binding.songList.setLayoutManager(layout);
        LibraryFolderAdapter folders = model.isFolderBrowsing()
                ? new LibraryFolderAdapter(path -> {
                    model.openFolder(path);
                    binding.songList.scrollToPosition(0);
                }) : null;
        var application = (com.audiopile.app.AudiopileApplication) binding.getRoot().getContext().getApplicationContext();
        LibraryGroupAdapter groups = model.getGroupKind() == null ? null
                : new LibraryGroupAdapter(model.getGroupKind(), application.getSongArtwork(), group -> {
                    model.browseGroups(model.getGroupKind(), group.key());
                    binding.songList.scrollToPosition(0);
                });
        RecyclerView.Adapter<?> prefix = folders != null ? folders : groups;
        binding.songList.setAdapter(prefix == null ? adapter : new ConcatAdapter(prefix, adapter));
        application.getSongArtwork().observe(owner, adapter);
        if (groups != null) application.getSongArtwork().observe(owner, groups);
        String[] playing = {null};
        Runnable mark = () -> {
            if (binding.songList.isShown()) adapter.setPlayingPath(playing[0]);
        };
        binding.songList.setTag(R.id.song_list, (Runnable) () -> {
            int index = adapter.indexOf(playing[0]);
            if (index >= 0 && prefix != null) index += prefix.getItemCount();
            PlayingSongRows.focus(binding.songList, index);
        });
        new PlaybackObserver(owner, application.getPlayback(), player -> {
            if (!binding.songList.isShown()) return;
            playing[0] = PlayingSongRows.libraryPath(binding.getRoot().getContext(), player);
            mark.run();
        });
        binding.searchInput.setText(model.getQuery());
        binding.searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                model.setQuery(text.toString());
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        model.getSelectedPaths().observe(owner, adapter::submitSelection);
        model.getTracks().observe(owner, state -> {
            List<LibraryTrack> tracks = state.getData() == null ? List.of() : state.getData();
            if (!model.getQuery().equals(String.valueOf(binding.searchInput.getText()))) {
                binding.searchInput.setText(model.getQuery());
            }
            if (folders != null) folders.submitList(model.getFolders());
            if (groups != null) groups.submitList(model.getGroups());
            adapter.submitTracks(tracks);
            mark.run();
            renderState(binding, model, state, tracks.size());
        });
    }

    private static void renderState(ContentLibrarySongsBinding binding, LibrarySongsViewModel model,
                                    UiState<List<LibraryTrack>> state, int count) {
        boolean loading = state.getStatus() == UiState.Status.LOADING;
        boolean error = state.getStatus() == UiState.Status.ERROR;
        int folderCount = model.getFolders().size();
        int groupCount = model.getGroups().size();
        boolean groupIndex = model.getGroupKind() != null && model.getSelectedGroup() == null;
        int rowCount = count + folderCount + groupCount;
        boolean empty = rowCount == 0 && !loading && state.getStatus() != UiState.Status.IDLE;
        binding.progress.setVisibility(loading ? View.VISIBLE : View.INVISIBLE);
        binding.emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        binding.songList.setVisibility(rowCount == 0 ? View.GONE : View.VISIBLE);
        binding.songCount.setVisibility(empty ? View.GONE : View.VISIBLE);
        var resources = binding.getRoot().getResources();
        binding.songCount.setText(error ? state.getMessage() : model.getQuery().isBlank()
                ? resources.getQuantityString(R.plurals.songs, model.getTotalCount(), model.getTotalCount())
                : resources.getString(R.string.filtered_song_count, count, model.getTotalCount()));
        if (model.isFolderBrowsing() && !error) {
            binding.songCount.setText(resources.getString(R.string.folder_contents_count,
                    resources.getQuantityString(R.plurals.folders, folderCount, folderCount),
                    binding.songCount.getText()));
        }
        if (groupIndex && !error) {
            binding.songCount.setText(resources.getQuantityString(
                    LibraryGroupAdapter.count(model.getGroupKind()), groupCount, groupCount));
        }
        binding.emptyState.setText(error ? state.getMessage() : resources.getString(
                !model.getQuery().isBlank() ? groupIndex ? R.string.no_matching_groups : R.string.no_search_results
                        : model.isFolderBrowsing() ? R.string.no_folder_songs
                        : model.getSelectedGroup() != null ? R.string.no_group_songs : R.string.no_library_songs));
    }
}
