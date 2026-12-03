package com.audiopile.app.ui.playback;

import android.content.Intent;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.media3.common.Player;

import com.audiopile.app.AudiopileApplication;
import com.audiopile.app.R;
import com.audiopile.app.databinding.ViewMiniPlayerBinding;
import com.audiopile.app.playback.PlaybackConnection;
import com.audiopile.app.playback.PlaybackObserver;
import com.audiopile.app.ui.common.LocalArtworkLoader;
import com.audiopile.app.ui.common.TapFeedback;
import com.google.android.material.snackbar.Snackbar;

/** Binds the persistent navigation-shell player without owning audio or queue state. */
public final class MiniPlayer {
    private final ViewMiniPlayerBinding view;
    private final LocalArtworkLoader artwork;
    private Player player;

    public MiniPlayer(AppCompatActivity activity, ViewMiniPlayerBinding view, Runnable onPlayPause) {
        this.view = view;
        var application = (AudiopileApplication) activity.getApplication();
        artwork = application.getSongArtwork();
        view.openPlayer.setOnClickListener(ignored ->
                activity.startActivity(new Intent(activity, NowPlayingActivity.class)));
        view.playPause.setOnClickListener(clicked -> {
            if (player == null) return;
            TapFeedback.click(clicked);
            PlaybackConnection.toggle(player);
            onPlayPause.run();
        });
        view.previous.setOnClickListener(clicked -> {
            if (player == null) return;
            TapFeedback.click(clicked);
            player.seekToPrevious();
        });
        view.next.setOnClickListener(clicked -> {
            if (player == null) return;
            TapFeedback.click(clicked);
            player.seekToNextMediaItem();
        });
        application.getPlayback().messages().observe(activity, event -> {
            String message = event == null ? null : event.consume();
            if (message != null) Snackbar.make(view.getRoot().getRootView(), message, Snackbar.LENGTH_LONG).show();
        });
        new PlaybackObserver(activity, application.getPlayback(), this::render);
    }

    private void render(Player player) {
        this.player = player;
        boolean visible = player != null && player.getCurrentMediaItem() != null;
        view.getRoot().setVisibility(visible ? View.VISIBLE : View.GONE);
        if (!visible) {
            artwork.cancel(view.artwork);
            return;
        }
        var metadata = player.getMediaMetadata();
        view.title.setText(metadata.title);
        view.artist.setText(player.getPlayerError() == null ? metadata.artist
                : view.getRoot().getContext().getString(R.string.playback_file_error));
        artwork.load(view.artwork, PlaybackConnection.path(player.getCurrentMediaItem()));
        PlayerViews.playButton(view.playPause, player);
        view.next.setEnabled(player.hasNextMediaItem());
        long duration = PlaybackConnection.duration(player);
        view.progress.setProgress(duration == 0 ? 0
                : (int) Math.min(1000, player.getCurrentPosition() * 1000 / duration));
    }
}
