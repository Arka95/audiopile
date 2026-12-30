package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
/**
 * Port that turns a playlist link into provider-independent playlist metadata (a
 * {@code ProviderPlaylist} with its Track entries). The import workflow depends only on this
 * interface; concrete providers implement it behind {@code PlaylistImporterRegistry}.
 */
@FunctionalInterface
public interface IPlaylistImporter {
    /** Returns the normalized form of a playlist link; the default accepts the link as already canonical. */
    default PlaylistLink canonical(PlaylistLink playlist) { return playlist; }
    /** Reads the playlist's name, Track entries and completeness from the provider, honoring cancellation. */
    ProviderPlaylist importPlaylist(PlaylistLink playlist, ICancellation cancellation) throws Exception;
}
