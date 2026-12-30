package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ItemPlaylistBinding;

/** Shares playlist row metadata and cover art between the home list and destination pickers. */
public final class PlaylistRows {
    private PlaylistRows() {}

    /** Bind the current library's home row through the same cover art and metadata path as a picker. */
    public static void bind(ItemPlaylistBinding binding, PlaylistSummary playlist) {
        var root = new LibraryPreferences(binding.getRoot().getContext()).getLibraryRoot();
        bind(binding, playlist, String.valueOf(root));
    }

    /** Bind captured-root cover art and accessible labels, replacing every recycled row's previous content. */
    public static void bind(ItemPlaylistBinding binding, PlaylistSummary playlist, String root) {
        if (playlist.isRemote()) {
            PlaylistCoverArt.bindRemote(binding.providerIcon, playlist.getRemotePlaylist().type());
        } else {
            PlaylistCoverArt.bindLocal(binding.providerIcon, root, playlist.getName());
        }
        binding.name.setText(playlist.getName());
        binding.details.setText(binding.getRoot().getResources().getQuantityString(
                com.audiopile.app.R.plurals.tracks, playlist.getTrackCount(), playlist.getTrackCount()));
    }
}
