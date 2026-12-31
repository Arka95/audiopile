package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.SharedLink;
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

    /**
     * Returns the canonical link and whether it is a playlist or one audio, without network access. Unsupported links
     * throw {@link IllegalArgumentException}; the default knows playlists only.
     */
    default SharedLink classify(String url) {
        PlaylistLink playlist = canonical(new PlaylistLink(url));
        return new SharedLink(playlist.url(), playlist.type(), LinkType.PLAYLIST);
    }

    /** Reads the data of the one Track an audio link points to; the default rejects the request as INVALID_INPUT. */
    default ProviderTrack importAudio(SharedLink audio, ICancellation cancellation) throws Exception {
        throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "Audio links are not supported here.");
    }
}
