package com.audiopile.app.ui.playback;

import android.widget.ImageButton;

import androidx.media3.common.Player;

import com.audiopile.app.R;
import com.audiopile.app.playback.PlaybackConnection;

import java.util.Locale;

/** Keeps shared transport presentation consistent between mini-player and Now Playing. */
final class PlayerViews {
    private PlayerViews() {}

    static void playButton(ImageButton button, Player player) {
        boolean playing = PlaybackConnection.isPlayRequested(player);
        button.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        button.setContentDescription(button.getContext().getString(playing ? R.string.pause : R.string.play));
    }

    static String time(long millis) {
        long seconds = Math.max(0, millis) / 1000;
        return seconds >= 3600
                ? String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }
}
