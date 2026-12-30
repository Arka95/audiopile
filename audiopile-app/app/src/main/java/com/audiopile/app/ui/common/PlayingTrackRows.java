package com.audiopile.app.ui.common;

import android.content.Context;

import androidx.annotation.Nullable;
import androidx.media3.common.Player;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ItemTrackBinding;
import com.audiopile.app.playback.PlaybackConnection;

/** Shares playing-row styling, library ownership and scroll focus across local track screens. */
public final class PlayingTrackRows {
    private PlayingTrackRows() {}

    /** Outline and tint the current row, resetting recycled rows to their normal appearance.
     * Both All Tracks and local playlists bind the same track layout through this method.
     */
    public static void bind(ItemTrackBinding binding, boolean playing) {
        Context context = binding.getRoot().getContext();
        binding.card.setStrokeColor(context.getColor(R.color.audiopile_now_playing_border));
        binding.card.setStrokeWidth(playing ? Math.round(2 * context.getResources().getDisplayMetrics().density) : 0);
        binding.title.setTextColor(context.getColor(
                playing ? R.color.audiopile_primary : R.color.audiopile_on_surface));
    }

    /** Resolve playback only for the selected library so equal paths in another root never highlight.
     * A missing player or current item clears the current screen's playing row.
     */
    @Nullable public static String libraryPath(Context context, @Nullable Player player) {
        var item = player == null ? null : player.getCurrentMediaItem();
        if (item == null) return null;
        var root = new LibraryPreferences(context).getLibraryRoot();
        return root != null && root.toString().equals(PlaybackConnection.root(item))
                ? PlaybackConnection.path(item) : null;
    }

    /** Bring a valid playing row into view with the same one-third viewport offset on both screens. */
    public static void focus(RecyclerView list, int position) {
        if (position >= 0 && list.getLayoutManager() instanceof LinearLayoutManager layout) {
            layout.scrollToPositionWithOffset(position, list.getHeight() / 3);
        }
    }
}
