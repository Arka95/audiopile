package com.audiopile.app.ui.common;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.lifecycle.LifecycleOwner;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.audiopile.app.R;
import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ContentLibrarySongsBinding;
import com.audiopile.app.playback.PlaybackConnection;
import com.audiopile.app.playback.PlaybackObserver;
import com.google.android.material.snackbar.Snackbar;

import java.util.List;
import java.util.function.Consumer;

/** Binds the themed song search, results and empty states shared by both library screens. */
public final class LibrarySongsContent {
    private LibrarySongsContent() {}

    /** Scroll the All Songs list to its playing row when the persistent mini-player is used. */
    public static void focusPlayingSong(ContentLibrarySongsBinding binding) {
        binding.nowPlayingMarker.focusNowPlayingSong();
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
     * The playing song's row is outlined and marked beside the list while the screen is started.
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
        binding.songList.setAdapter(adapter);
        var application = (com.audiopile.app.AudiopileApplication) binding.getRoot().getContext().getApplicationContext();
        application.getSongArtwork().observe(owner, adapter);
        String[] playing = {null};
        Runnable mark = () -> {
            if (binding.songList.isShown()) {
                binding.nowPlayingMarker.setPosition(adapter.setPlayingPath(playing[0]), adapter.getItemCount());
            }
        };
        binding.nowPlayingMarker.setOnJump(() -> {
            int index = adapter.indexOf(playing[0]);
            if (index >= 0) layout.scrollToPositionWithOffset(index, binding.songList.getHeight() / 3);
        });
        new PlaybackObserver(owner, application.getPlayback(), player -> {
            if (!binding.songList.isShown()) return;
            playing[0] = playingLibraryPath(binding.getRoot().getContext(), player);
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
            adapter.submitTracks(tracks);
            mark.run();
            renderState(binding, model, state, tracks.size());
        });
    }

    /** Return the playing song's playlist path when it belongs to the current library, else null. */
    @Nullable
    private static String playingLibraryPath(Context context, @Nullable Player player) {
        MediaItem item = player == null ? null : player.getCurrentMediaItem();
        if (item == null) return null;
        var root = new LibraryPreferences(context).getLibraryRoot();
        return root != null && root.toString().equals(PlaybackConnection.root(item))
                ? PlaybackConnection.path(item) : null;
    }

    private static void renderState(ContentLibrarySongsBinding binding, LibrarySongsViewModel model,
                                    UiState<List<LibraryTrack>> state, int count) {
        boolean loading = state.getStatus() == UiState.Status.LOADING;
        boolean error = state.getStatus() == UiState.Status.ERROR;
        boolean empty = count == 0 && !loading && state.getStatus() != UiState.Status.IDLE;
        binding.progress.setVisibility(loading ? View.VISIBLE : View.INVISIBLE);
        binding.emptyState.setVisibility(empty ? View.VISIBLE : View.GONE);
        binding.songList.setVisibility(count == 0 ? View.GONE : View.VISIBLE);
        binding.songCount.setVisibility(empty ? View.GONE : View.VISIBLE);
        var resources = binding.getRoot().getResources();
        binding.songCount.setText(error ? state.getMessage() : model.getQuery().isBlank()
                ? resources.getQuantityString(R.plurals.songs, model.getTotalCount(), model.getTotalCount())
                : resources.getString(R.string.filtered_song_count, count, model.getTotalCount()));
        binding.emptyState.setText(error ? state.getMessage() : resources.getString(
                model.getQuery().isBlank() ? R.string.no_library_songs : R.string.no_search_results));
    }
}
