package com.audiopile.app.ui.playback;

import android.os.Bundle;
import android.view.View;
import android.widget.SeekBar;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.view.WindowCompat;
import androidx.media3.common.Player;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.databinding.ActivityNowPlayingBinding;
import com.audiopile.app.playback.PlaybackConnection;
import com.audiopile.app.playback.PlaybackObserver;
import com.audiopile.app.playback.PlaybackGesture;
import com.audiopile.app.playback.PlaybackQueue;
import com.audiopile.app.ui.common.LocalArtworkLoader;
import com.audiopile.app.ui.common.ScreenInsets;
import com.audiopile.app.ui.common.LibrarySongsViewModel;
import com.audiopile.app.ui.common.LocalSongMenu;
import com.audiopile.app.ui.common.SongFileActions;
import com.audiopile.app.ui.common.AddToPlaylistViewModel;
import com.audiopile.app.ui.common.UiState;
import com.audiopile.app.data.storage.LibraryPreferences;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;

/** Presents the current service-owned song with transport, position and queue controls. */
public final class NowPlayingActivity extends AppCompatActivity {
    private ActivityNowPlayingBinding view;
    private LocalArtworkLoader artwork;
    private Player player;
    private boolean seeking;
    private PlaybackQueueDialog queue;
    private PopupMenu songOptions;
    private LibrarySongsViewModel files;
    private AddToPlaylistViewModel playlists;
    private AlertDialog playlistPicker;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        view = ActivityNowPlayingBinding.inflate(getLayoutInflater());
        setContentView(view.getRoot());
        ScreenInsets.apply(getWindow(), view.getRoot());
        getWindow().setStatusBarColor(getColor(R.color.player_gradient_top));
        getWindow().setNavigationBarColor(getColor(R.color.player_background));
        var bars = WindowCompat.getInsetsController(getWindow(), view.getRoot());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);
        var application = (AudiopileApplication) getApplication();
        artwork = application.getSongArtwork();
        files = new ViewModelProvider(this).get(LibrarySongsViewModel.class);
        playlists = new ViewModelProvider(this).get(AddToPlaylistViewModel.class);
        SongFileActions.bind(this, view.getRoot(), files, () -> {});
        bindPlaylistPicker();
        setupControls();
        setupGestures();
        application.getPlayback().messages().observe(this, event -> {
            String message = event == null ? null : event.consume();
            if (message != null) Snackbar.make(view.getRoot(), message, Snackbar.LENGTH_LONG).show();
        });
        new PlaybackObserver(this, application.getPlayback(), this::render);
    }

    private void setupControls() {
        view.toolbar.setNavigationIcon(R.drawable.ic_collapse_player);
        view.toolbar.setNavigationContentDescription(R.string.back);
        view.toolbar.setNavigationOnClickListener(ignored -> getOnBackPressedDispatcher().onBackPressed());
        var overflow = androidx.appcompat.content.res.AppCompatResources.getDrawable(this, R.drawable.ic_more_vert);
        if (overflow != null) overflow.mutate().setTint(getColor(R.color.player_foreground));
        view.toolbar.setOverflowIcon(overflow);
        view.toolbar.getMenu().add(0, R.string.open_external_player, 0, R.string.open_external_player);
        view.toolbar.setOnMenuItemClickListener(item -> {
            if (player != null) {
                if (item.getItemId() == R.string.open_external_player && currentLibrarySong()) {
                    player.pause();
                    var song = player.getCurrentMediaItem();
                    files.performFileAction(PlaybackConnection.path(song), LocalSongMenu.Action.OPEN_PLAYER,
                            PlaybackConnection.root(song));
                }
            }
            return true;
        });
        view.playPause.setOnClickListener(ignored -> { if (player != null) PlaybackConnection.toggle(player); });
        view.previous.setOnClickListener(ignored -> { if (player != null) player.seekToPrevious(); });
        view.next.setOnClickListener(ignored -> { if (player != null) player.seekToNextMediaItem(); });
        view.shuffle.setOnClickListener(ignored -> {
            if (player != null) player.setShuffleModeEnabled(!player.getShuffleModeEnabled());
        });
        view.repeat.setOnClickListener(ignored -> {
            if (player != null) player.setRepeatMode(switch (player.getRepeatMode()) {
                case Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL;
                case Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE;
                case Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF;
                default -> Player.REPEAT_MODE_OFF;
            });
        });
        view.queue.setOnClickListener(ignored -> {
            if (player != null && (queue == null || !queue.isShowing())) {
                queue = new PlaybackQueueDialog(this, player);
                queue.show();
            }
        });
        view.share.setOnClickListener(ignored -> {
            if (currentLibrarySong()) {
                var song = player.getCurrentMediaItem();
                files.performFileAction(PlaybackConnection.path(song), LocalSongMenu.Action.SHARE,
                        PlaybackConnection.root(song));
            }
        });
        view.options.setOnClickListener(ignored -> {
            if (songOptions != null) songOptions.dismiss();
            PopupMenu menu = new PopupMenu(this, view.options);
            songOptions = menu;
            menu.setOnDismissListener(ignoredDismiss -> {
                if (songOptions == menu) songOptions = null;
            });
            menu.getMenu().add(0, R.string.add_to_queue, 0, R.string.add_to_queue);
            menu.getMenu().add(0, R.string.add_to_playlist, 1, R.string.add_to_playlist);
            menu.setOnMenuItemClickListener(item -> {
                if (currentLibrarySong()) {
                    var song = player.getCurrentMediaItem();
                    if (item.getItemId() == R.string.add_to_queue) {
                        var metadata = song.mediaMetadata;
                        var track = new PlaybackQueue.Track(PlaybackConnection.path(song),
                                metadata.title == null ? "" : metadata.title.toString(),
                                metadata.artist == null ? "" : metadata.artist.toString());
                        if (((AudiopileApplication) getApplication()).getPlayback().addToQueue(track)) {
                            Snackbar.make(view.getRoot(), R.string.song_added_to_queue, Snackbar.LENGTH_SHORT).show();
                        }
                    } else {
                        playlists.choose(PlaybackConnection.root(song), PlaybackConnection.path(song));
                    }
                }
                return true;
            });
            menu.show();
        });
        view.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { seeking = true; }
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && player != null) {
                    long position = PlaybackConnection.duration(player) * progress / 1000;
                    showTime(position);
                    if (!seeking) player.seekTo(position);
                }
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                if (player != null) player.seekTo(PlaybackConnection.duration(player) * bar.getProgress() / 1000);
                seeking = false;
            }
        });
    }

    private void render(Player player) {
        this.player = player;
        boolean available = player != null && player.getCurrentMediaItem() != null;
        view.playPause.setEnabled(available);
        view.previous.setEnabled(available);
        view.next.setEnabled(available && player.hasNextMediaItem());
        view.shuffle.setEnabled(available);
        view.repeat.setEnabled(available);
        view.queue.setEnabled(available);
        view.share.setEnabled(available);
        view.options.setEnabled(available);
        view.seek.setEnabled(available && player.isCurrentMediaItemSeekable() && PlaybackConnection.duration(player) > 0);
        PlayerViews.playButton(view.playPause, player);
        if (!available) {
            view.title.setText(R.string.nothing_playing);
            view.artist.setText("");
            view.status.setVisibility(View.GONE);
            view.buffering.setVisibility(View.GONE);
            view.seek.setProgress(0);
            view.elapsed.setText("");
            view.duration.setText("");
            artwork.cancel(view.artwork);
            view.artwork.setImageResource(R.mipmap.ic_launcher);
            return;
        }
        var metadata = player.getMediaMetadata();
        view.title.setText(metadata.title);
        view.artist.setText(metadata.artist);
        artwork.loadLarge(view.artwork, PlaybackConnection.path(player.getCurrentMediaItem()));
        boolean failed = player.getPlayerError() != null;
        boolean buffering = player.getPlaybackState() == Player.STATE_BUFFERING;
        view.status.setVisibility(failed ? View.VISIBLE : View.GONE);
        if (failed) view.status.setText(R.string.playback_file_error);
        view.buffering.setVisibility(buffering && !failed ? View.VISIBLE : View.GONE);
        view.shuffle.setSelected(player.getShuffleModeEnabled());
        view.shuffle.setContentDescription(getString(player.getShuffleModeEnabled()
                ? R.string.shuffle_on : R.string.shuffle_off));
        int repeat = player.getRepeatMode();
        view.repeat.setImageResource(repeat == Player.REPEAT_MODE_ONE ? R.drawable.ic_repeat_one : R.drawable.ic_repeat);
        view.repeat.setSelected(repeat != Player.REPEAT_MODE_OFF);
        view.repeat.setContentDescription(getString(repeat == Player.REPEAT_MODE_OFF ? R.string.repeat_off
                : repeat == Player.REPEAT_MODE_ONE ? R.string.repeat_one : R.string.repeat_all));
        if (!seeking) {
            long duration = PlaybackConnection.duration(player);
            view.seek.setProgress(duration == 0 ? 0
                    : (int) Math.min(1000, player.getCurrentPosition() * 1000 / duration));
            showTime(player.getCurrentPosition());
        }
    }

    private void showTime(long position) {
        view.elapsed.setText(PlayerViews.time(position));
        view.duration.setText(PlayerViews.time(PlaybackConnection.duration(player)));
    }

    private void setupGestures() {
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        new NowPlayingGestures(view.artwork, direction -> {
            if (player == null || player.getCurrentMediaItem() == null) return;
            if (direction == PlaybackGesture.Transport.PREVIOUS) player.seekToPreviousMediaItem();
            if (direction == PlaybackGesture.Transport.NEXT) player.seekToNextMediaItem();
        });
    }

    private boolean currentLibrarySong() {
        if (player == null || player.getCurrentMediaItem() == null) return false;
        var root = new LibraryPreferences(this).getLibraryRoot();
        if (root != null && root.toString().equals(PlaybackConnection.root(player.getCurrentMediaItem()))) return true;
        Snackbar.make(view.getRoot(), R.string.playback_library_changed, Snackbar.LENGTH_LONG).show();
        return false;
    }

    /** Show destinations for the song captured when Options was selected.
     * Playback may advance while the picker is open without changing which song is added.
     */
    private void bindPlaylistPicker() {
        playlists.choices().observe(this, event -> {
            var state = event == null ? null : event.consume();
            if (state == null) return;
            if (state.getStatus() == UiState.Status.ERROR) {
                Snackbar.make(view.getRoot(), state.getMessage(), Snackbar.LENGTH_LONG).show();
                return;
            }
            var selection = state.getData();
            if (selection == null) return;
            if (selection.playlists().isEmpty()) {
                Snackbar.make(view.getRoot(), R.string.no_local_playlists_to_add, Snackbar.LENGTH_LONG).show();
                return;
            }
            if (playlistPicker != null) playlistPicker.dismiss();
            String[] names = selection.playlists().stream().map(playlist -> playlist.getName()).toArray(String[]::new);
            playlistPicker = new MaterialAlertDialogBuilder(this).setTitle(R.string.add_to_playlist)
                    .setItems(names, (dialog, position) -> playlists.add(selection, selection.playlists().get(position)))
                    .setNegativeButton(R.string.cancel, null).show();
        });
        playlists.messages().observe(this, event -> {
            String message = event == null ? null : event.consume();
            if (message != null) Snackbar.make(view.getRoot(), message, Snackbar.LENGTH_LONG).show();
        });
    }

    @Override protected void onStop() {
        seeking = false;
        if (queue != null) queue.dismiss();
        if (songOptions != null) songOptions.dismiss();
        if (playlistPicker != null) playlistPicker.dismiss();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (artwork != null) artwork.cancel(view.artwork);
        super.onDestroy();
    }
}
