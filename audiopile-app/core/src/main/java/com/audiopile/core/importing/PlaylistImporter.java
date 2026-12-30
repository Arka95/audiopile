package com.audiopile.core.importing;

import com.audiopile.core.interfaces.Cancellation;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
/** Provider-independent import port consumed by the shared workflow's import action. */
@FunctionalInterface
public interface PlaylistImporter {
    default PlaylistLink canonical(PlaylistLink playlist) { return playlist; }
    ProviderPlaylist importPlaylist(PlaylistLink playlist, Cancellation cancellation) throws Exception;
}
