package com.audiopile.app.ui.playback;

import android.os.Bundle;
import android.view.View;
import android.widget.SeekBar;

import androidx.appcompat.app.AppCompatActivity;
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
import com.audiopile.app.ui.common.LocalCoverArtLoader;
import com.audiopile.app.ui.common.PlayingTrackRows;
import com.audiopile.app.ui.common.ScreenInsets;
import com.audiopile.app.ui.common.LibraryTracksViewModel;
import com.audiopile.app.ui.common.LocalAudioMenu;
import com.audiopile.app.ui.common.AudioFileActions;
import com.audiopile.app.ui.common.AddToPlaylistViewModel;
import com.audiopile.app.ui.common.AddToPlaylistSheet;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.ui.home.DownloadsActivity;
import androidx.lifecycle.ViewModelProvider;
import com.audiopile.app.ui.common.UiPrompts;
import com.google.android.material.snackbar.Snackbar;

/** Presents the current service-owned track with transport, position and queue controls. */
public final class NowPlayingActivity extends AppCompatActivity {
    private ActivityNowPlayingBinding view;
    private LocalCoverArtLoader coverArt;
    private Player player;
    private boolean seeking;
    /** The online song whose download was requested from this screen, so that it is queued once. */
    private String requestedDownload = "";
    private PlaybackQueueDialog queue;
    private PopupMenu audioOptions;
    private LibraryTracksViewModel files;
    private AddToPlaylistViewModel playlists;
    private AddToPlaylistSheet playlistSheet;
    private FavouriteTrackViewModel favourites;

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
        coverArt = application.getTrackCoverArt();
        files = new ViewModelProvider(this).get(LibraryTracksViewModel.class);
        playlists = new ViewModelProvider(this).get(AddToPlaylistViewModel.class);
        favourites = new ViewModelProvider(this).get(FavouriteTrackViewModel.class);
        AudioFileActions.bind(this, view.getRoot(), files, () -> {});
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
        view.backButton.setOnClickListener(clicked -> {
            com.audiopile.app.ui.common.TapFeedback.click(clicked);
            getOnBackPressedDispatcher().onBackPressed();
        });
        var overflow = androidx.appcompat.content.res.AppCompatResources.getDrawable(this, R.drawable.ic_more_vert);
        if (overflow != null) overflow.mutate().setTint(getColor(R.color.player_foreground));
        view.toolbar.setOverflowIcon(overflow);
        view.toolbar.getMenu().add(0, R.string.open_external_player, 1, R.string.open_external_player);
        view.toolbar.setOnMenuItemClickListener(item -> {
            if (player != null) {
                if (item.getItemId() == R.string.open_external_player && currentLibraryTrack()) {
                    player.pause();
                    var track = player.getCurrentMediaItem();
                    files.performFileAction(PlaybackConnection.path(track), LocalAudioMenu.Action.OPEN_PLAYER,
                            PlaybackConnection.root(track));
                }
            }
            return true;
        });
        view.equalizer.setOnClickListener(clicked -> {
            com.audiopile.app.ui.common.TapFeedback.click(clicked);
            startActivity(new android.content.Intent(this,
                    com.audiopile.app.ui.equalizer.EqualizerActivity.class));
        });
        PlayerViews.bindTransport(view.playPause, view.previous, view.next, () -> player, () -> {});
        view.shuffle.setOnClickListener(clicked -> {
            if (player == null) return;
            com.audiopile.app.ui.common.TapFeedback.tick(clicked);
            player.setShuffleModeEnabled(!player.getShuffleModeEnabled());
        });
        view.repeat.setOnClickListener(clicked -> {
            if (player != null) com.audiopile.app.ui.common.TapFeedback.tick(clicked);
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
            if (!onlineUrl().isEmpty()) {
                downloadOnlineSong();
                return;
            }
            if (currentLibraryTrack()) {
                var track = player.getCurrentMediaItem();
                files.performFileAction(PlaybackConnection.path(track), LocalAudioMenu.Action.SHARE,
                        PlaybackConnection.root(track));
            }
        });
        view.options.setOnClickListener(ignored -> {
            if (audioOptions != null) audioOptions.dismiss();
            PopupMenu menu = UiPrompts.popup(this, view.options);
            audioOptions = menu;
            menu.setOnDismissListener(ignoredDismiss -> {
                if (audioOptions == menu) audioOptions = null;
            });
            menu.getMenu().add(0, R.string.add_to_queue, 0, R.string.add_to_queue);
            menu.getMenu().add(0, R.string.add_to_playlist, 1, R.string.add_to_playlist);
            menu.getMenu().add(0, R.string.fill_details, 2, R.string.fill_details);
            menu.getMenu().add(0, R.string.delete, 3, R.string.delete);
            menu.setOnMenuItemClickListener(item -> {
                if (currentLibraryTrack()) {
                    var track = player.getCurrentMediaItem();
                    if (item.getItemId() == R.string.delete) {
                        CharSequence title = track.mediaMetadata.title;
                        AudioFileActions.request(this, files, LocalAudioMenu.Action.DELETE,
                                PlaybackConnection.path(track), title == null ? "" : title.toString(),
                                PlaybackConnection.root(track));
                    } else if (item.getItemId() == R.string.fill_details) {
                        files.performFileAction(PlaybackConnection.path(track), LocalAudioMenu.Action.FILL_DETAILS,
                                PlaybackConnection.root(track));
                    } else if (item.getItemId() == R.string.add_to_queue) {
                        var metadata = track.mediaMetadata;
                        var queueTrack = new PlaybackQueue.Track(PlaybackConnection.path(track),
                                metadata.title == null ? "" : metadata.title.toString(),
                                metadata.artist == null ? "" : metadata.artist.toString());
                        if (((AudiopileApplication) getApplication()).getPlayback().addToQueue(queueTrack)) {
                            Snackbar.make(view.getRoot(), R.string.track_added_to_queue, Snackbar.LENGTH_SHORT).show();
                        }
                    } else {
                        playlists.choose(PlaybackConnection.root(track), PlaybackConnection.path(track));
                    }
                }
                return true;
            });
            menu.show();
        });
        view.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {
                seeking = true;
                com.audiopile.app.ui.common.TapFeedback.tick(bar);
            }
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
                com.audiopile.app.ui.common.TapFeedback.tick(bar);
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
        view.favourite.setEnabled(available);
        if (available) {
            var item = player.getCurrentMediaItem();
            var root = new LibraryPreferences(this).getLibraryRoot();
            boolean inLibrary = root != null && root.toString().equals(PlaybackConnection.root(item));
            favourites.check(PlaybackConnection.root(item), inLibrary ? PlaybackConnection.path(item) : null);
        } else {
            favourites.check(null, null);
        }
        renderFavourite();
        renderOnlineSong();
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
            coverArt.cancel(view.coverArt);
            view.coverArt.setImageResource(R.drawable.ic_album_placeholder);
            return;
        }
        var metadata = player.getMediaMetadata();
        if (!android.text.TextUtils.equals(view.title.getText(), metadata.title)) view.title.setText(metadata.title);
        view.artist.setText(metadata.artist);
        coverArt.loadLarge(view.coverArt, PlayingTrackRows.libraryPath(this, player));
        boolean failed = player.getPlayerError() != null;
        boolean buffering = player.getPlaybackState() == Player.STATE_BUFFERING;
        view.status.setVisibility(failed ? View.VISIBLE : View.GONE);
        if (failed) view.status.setText(PlaybackConnection.errorMessage(player));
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

    /** Returns the link of the playing song when it is streamed, or "" for a library song. */
    private String onlineUrl() {
        return player == null ? "" : PlaybackConnection.onlineUrl(player.getCurrentMediaItem());
    }

    /** A streamed song has no file, so the file actions are hidden and Share becomes Download. */
    private void renderOnlineSong() {
        String url = onlineUrl();
        boolean online = !url.isEmpty();
        view.favourite.setVisibility(online ? View.INVISIBLE : View.VISIBLE);
        ((View) view.options.getParent()).setVisibility(online ? View.GONE : View.VISIBLE);
        view.toolbar.getMenu().findItem(R.string.open_external_player).setVisible(!online);
        view.share.setImageResource(online ? R.drawable.ic_download : R.drawable.ic_share);
        int label = online ? R.string.download : R.string.share_audio;
        view.share.setContentDescription(getString(label));
        view.shareLabel.setText(label);
        if (online) view.share.setEnabled(!url.equals(requestedDownload));
    }

    /** Queues the streamed song like a download from Search, which also adds it to Favourites. */
    private void downloadOnlineSong() {
        if (new LibraryPreferences(this).getLibraryRoot() == null) {
            Snackbar.make(view.getRoot(), R.string.library_not_configured, Snackbar.LENGTH_LONG).show();
            return;
        }
        requestedDownload = onlineUrl();
        ImportJobs.enqueue(this, ((AudiopileApplication) getApplication()).getPlaylistImporters()
                .sharedLinks(java.util.List.of(requestedDownload)));
        renderOnlineSong();
        Snackbar.make(view.getRoot(), getResources().getQuantityString(R.plurals.downloads_queued, 1, 1),
                Snackbar.LENGTH_LONG).setAction(R.string.downloads_tab, clicked ->
                startActivity(DownloadsActivity.createIntent(this, null))).show();
    }

    private void showTime(long position) {
        view.elapsed.setText(PlayerViews.time(position));
        view.duration.setText(PlayerViews.time(PlaybackConnection.duration(player)));
    }

    private void setupGestures() {
        setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);
        new NowPlayingGestures(view.coverArt, new NowPlayingGestures.IActions() {
            @Override public boolean canTransport(PlaybackGesture.Transport direction) {
                if (player == null || player.getCurrentMediaItem() == null) return false;
                return direction == PlaybackGesture.Transport.PREVIOUS ? player.hasPreviousMediaItem()
                        : player.hasNextMediaItem();
            }

            @Override public void transport(PlaybackGesture.Transport direction) {
                if (!canTransport(direction)) return;
                fadeInTrackText();
                if (direction == PlaybackGesture.Transport.PREVIOUS) player.seekToPreviousMediaItem();
                if (direction == PlaybackGesture.Transport.NEXT) player.seekToNextMediaItem();
            }
        });
    }

    /** Cross-fade title and artist so gesture skips change text smoothly with the sliding cover. */
    private void fadeInTrackText() {
        for (View text : new View[] {view.title, view.artist}) {
            text.animate().cancel();
            text.setAlpha(0f);
            text.animate().alpha(1f).setDuration(260).start();
        }
    }

    private boolean currentLibraryTrack() {
        if (player == null || player.getCurrentMediaItem() == null) return false;
        var root = new LibraryPreferences(this).getLibraryRoot();
        if (root != null && root.toString().equals(PlaybackConnection.root(player.getCurrentMediaItem()))) return true;
        Snackbar.make(view.getRoot(), R.string.playback_library_changed, Snackbar.LENGTH_LONG).show();
        return false;
    }

    /** Show the Spotify-style destination sheet and keep the favourite heart in sync with the track.
     * Playback may advance while the sheet is open without changing which track is added.
     */
    private void bindPlaylistPicker() {
        playlistSheet = AddToPlaylistSheet.bind(this, view.getRoot(), playlists, created -> {}, added -> {
            if (!added.playlist().getName().equalsIgnoreCase(
                    com.audiopile.core.library.PlaylistNames.FAVOURITES) || player == null
                    || player.getCurrentMediaItem() == null) return;
            var current = player.getCurrentMediaItem();
            if (added.path().equals(PlaybackConnection.path(current))
                    && added.root().equals(PlaybackConnection.root(current))) {
                favourites.refresh(added.root(), added.path());
            }
        });
        favourites.state().observe(this, state -> renderFavourite());
        favourites.messages().observe(this, event -> {
            String message = event == null ? null : event.consume();
            if (message != null) Snackbar.make(view.getRoot(), message, Snackbar.LENGTH_SHORT).show();
        });
        view.favourite.setOnClickListener(clicked -> {
            if (!currentLibraryTrack()) return;
            com.audiopile.app.ui.common.TapFeedback.click(clicked);
            var track = player.getCurrentMediaItem();
            favourites.toggle(PlaybackConnection.root(track), PlaybackConnection.path(track));
        });
    }

    private void renderFavourite() {
        var state = favourites.state().getValue();
        String path = player == null || player.getCurrentMediaItem() == null ? null
                : PlaybackConnection.path(player.getCurrentMediaItem());
        String root = player == null || player.getCurrentMediaItem() == null ? null
                : PlaybackConnection.root(player.getCurrentMediaItem());
        boolean known = state != null && state.path().equals(path)
                && java.util.Objects.equals(state.root(), root);
        boolean favourite = known && state.favourite();
        view.favourite.setEnabled(known);
        view.favourite.setImageResource(favourite ? R.drawable.ic_favorite : R.drawable.ic_favorite_border);
        view.favourite.setImageTintList(android.content.res.ColorStateList.valueOf(
                getColor(favourite ? R.color.player_accent : R.color.player_foreground)));
        view.favourite.setContentDescription(getString(
                favourite ? R.string.remove_from_favourites : R.string.add_to_favourites));
    }

    @Override protected void onStop() {
        seeking = false;
        if (queue != null) queue.dismiss();
        if (audioOptions != null) audioOptions.dismiss();
        if (playlistSheet != null) playlistSheet.dismiss();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (coverArt != null) coverArt.cancel(view.coverArt);
        super.onDestroy();
    }
}
