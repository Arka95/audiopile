package com.audiopile.app.ui.search;

import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;

import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.Player;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.databinding.ContentSongSearchBinding;
import com.audiopile.app.playback.PlaybackConnection;
import com.audiopile.app.playback.PlaybackObserver;
import com.audiopile.app.playback.PlaybackQueue;
import com.audiopile.app.recommendations.OnlineTrack;
import com.audiopile.app.ui.common.AddToPlaylistSheet;
import com.audiopile.app.ui.common.UiState;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.snackbar.Snackbar;

import java.util.List;

/**
 * The Search page: finds songs online, plays a tapped result with the app's player and offers Download and Add to
 * playlist. The activity that shows it owns the library folder prompt and the download queue.
 */
public final class SongSearchContent {
    /** What the page needs from its activity. */
    public interface IHost {
        /** Queues the song for download; returns false when the library folder has to be chosen first. */
        boolean download(OnlineTrack song);

        /** Returns whether a library folder is set, and asks for one when it is not. */
        boolean requireLibrary();
    }

    private final AppCompatActivity owner;
    private final ContentSongSearchBinding view;
    private final SongSearchViewModel model;
    private final SongResultAdapter adapter;
    private final PlaybackConnection playback;
    private BottomSheetDialog playlists;
    private Player player;

    public SongSearchContent(AppCompatActivity owner, ContentSongSearchBinding view, IHost host) {
        this.owner = owner;
        this.view = view;
        playback = ((AudiopileApplication) owner.getApplication()).getPlayback();
        model = new ViewModelProvider(owner).get(SongSearchViewModel.class);
        adapter = new SongResultAdapter(new SongResultAdapter.IListener() {
            @Override public void play(OnlineTrack song) { playOrPause(song); }
            @Override public void download(OnlineTrack song) {
                if (host.download(song)) model.markRequested(song);
            }
            @Override public void addToPlaylist(OnlineTrack song) {
                if (host.requireLibrary()) model.chooseDestination(song);
            }
        });
        view.songResults.setLayoutManager(new LinearLayoutManager(owner));
        view.songResults.setAdapter(adapter);
        view.songSearchInput.setOnEditorActionListener((input, action, key) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH && key == null) return false;
            if (key == null || key.getAction() == KeyEvent.ACTION_DOWN) search();
            return true;
        });
        view.songSearchRetry.setOnClickListener(clicked -> model.search(model.getText()));
        model.getRows().observe(owner, this::render);
        observeDestinations();
        new PlaybackObserver(owner, playback, this::showPlayback);
    }

    /** Hides the keyboard when a search starts or the page is left. */
    public void clearFocus() {
        view.songSearchInput.clearFocus();
        owner.getSystemService(InputMethodManager.class)
                .hideSoftInputFromWindow(view.getRoot().getWindowToken(), 0);
    }

    private void search() {
        String typed = String.valueOf(view.songSearchInput.getText());
        if (typed.isBlank()) return;
        clearFocus();
        model.search(typed);
    }

    /** Plays a result as the only song in the queue, or pauses and resumes it when the player already has it. */
    private void playOrPause(OnlineTrack song) {
        if (player != null && song.url().equals(PlaybackConnection.onlineUrl(player.getCurrentMediaItem()))) {
            PlaybackConnection.toggle(player);
        } else {
            playback.play(PlaybackQueue.online(song.url(), song.title(), song.artist()));
        }
    }

    private void showPlayback(Player updated) {
        player = updated;
        String url = updated == null ? "" : PlaybackConnection.onlineUrl(updated.getCurrentMediaItem());
        adapter.setPlayback(url.isEmpty() ? SongResultAdapter.Playback.NONE : new SongResultAdapter.Playback(url,
                PlaybackConnection.isPlayRequested(updated), updated.getPlaybackState() == Player.STATE_BUFFERING));
    }

    private void render(UiState<List<SongSearchViewModel.Row>> state) {
        List<SongSearchViewModel.Row> rows = state.getData() == null ? List.of() : state.getData();
        boolean loading = state.getStatus() == UiState.Status.LOADING;
        adapter.submitList(rows);
        view.songSearchProgress.setVisibility(loading ? View.VISIBLE : View.INVISIBLE);
        view.songResults.setVisibility(rows.isEmpty() ? View.GONE : View.VISIBLE);
        view.songSearchMessage.setVisibility(rows.isEmpty() && !loading ? View.VISIBLE : View.GONE);
        view.songSearchRetry.setVisibility(
                state.getStatus() == UiState.Status.ERROR ? View.VISIBLE : View.GONE);
        view.songSearchMessageText.setText(switch (state.getStatus()) {
            case ERROR -> state.getMessage();
            case SUCCESS -> owner.getString(R.string.search_no_songs, model.getText());
            default -> owner.getString(R.string.search_intro);
        });
    }

    /** Opens the playlist list once the playlists are loaded, and reports when they cannot be used. */
    private void observeDestinations() {
        model.getDestinations().observe(owner, event -> {
            var selection = event == null ? null : event.consume();
            if (selection == null) return;
            if (playlists != null) playlists.dismiss();
            playlists = AddToPlaylistSheet.chooseDestination(owner, selection.root(), selection.playlists(),
                    playlist -> model.addToPlaylist(selection, playlist.getDocumentUri()));
        });
        model.getMessages().observe(owner, event -> {
            Integer message = event == null ? null : event.consume();
            if (message != null) Snackbar.make(view.getRoot(), message, Snackbar.LENGTH_LONG).show();
        });
    }
}
