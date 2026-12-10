package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.databinding.ItemPlaylistBinding;

/** Shares playlist row metadata and artwork between the home list and destination pickers. */
public final class PlaylistRows {
    private PlaylistRows() {}

    /** Bind the current library's home row through the same artwork and metadata path as a picker. */
    public static void bind(ItemPlaylistBinding binding, PlaylistSummary playlist) {
        var root = new LibraryPreferences(binding.getRoot().getContext()).getLibraryRoot();
        bind(binding, playlist, String.valueOf(root));
    }

    /** Bind captured-root artwork and accessible labels, replacing every recycled row's previous content. */
    public static void bind(ItemPlaylistBinding binding, PlaylistSummary playlist, String root) {
        if (playlist.isRemote()) {
            PlaylistArtwork.bindRemote(binding.providerIcon, playlist.getRemotePlaylist().type());
        } else {
            PlaylistArtwork.bindLocal(binding.providerIcon, root, playlist.getName());
        }
        binding.name.setText(playlist.getName());
        binding.details.setText(binding.getRoot().getResources().getQuantityString(
                com.audiopile.app.R.plurals.songs, playlist.getSongCount(), playlist.getSongCount()));
    }
}
