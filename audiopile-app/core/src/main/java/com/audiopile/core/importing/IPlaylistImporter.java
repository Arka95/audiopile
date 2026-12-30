package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
/** Provider-independent import port consumed by the shared workflow's import action. */
@FunctionalInterface
public interface IPlaylistImporter {
    default PlaylistLink canonical(PlaylistLink playlist) { return playlist; }
    ProviderPlaylist importPlaylist(PlaylistLink playlist, ICancellation cancellation) throws Exception;
}
