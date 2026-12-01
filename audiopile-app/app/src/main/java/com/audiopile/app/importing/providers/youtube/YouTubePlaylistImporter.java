package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.PlaylistImporter;
import com.audiopile.app.importing.PlaylistImport;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.SongRetryHandler;

import java.util.Objects;

/** Imports YouTube and YouTube Music playlist metadata into the unchanged shared action chain. */
public final class YouTubePlaylistImporter extends PlaylistImporter {
    private final PlaylistImport metadata;

    public YouTubePlaylistImporter(PlaylistImport metadata) {
        super(PlaylistType.YOUTUBE);
        this.metadata = Objects.requireNonNull(metadata);
    }

    @Override protected String canonicalUrl(String url) {
        return YouTubeLinks.canonical(url);
    }

    /** Request typed playlist metadata through the injected, owned extraction boundary.
     * NewPipe supplies the same attributed tracks and explicit completeness flags as other providers.
     */
    @Override protected RemotePlaylist extract(
            Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception {
        return metadata.importPlaylist(playlist, cancellation);
    }
}
