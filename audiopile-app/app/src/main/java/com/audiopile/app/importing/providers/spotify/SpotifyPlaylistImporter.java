package com.audiopile.app.importing.providers.spotify;

import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.PlaylistImporter;
import com.audiopile.app.importing.PlaylistPageReader;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.SongRetryHandler;

import java.util.Objects;
import java.io.IOException;

/** Spotify-specific extraction plugs publicly available metadata into the shared import workflow. */
public final class SpotifyPlaylistImporter extends PlaylistImporter {
    private final PlaylistPageReader pages;

    public SpotifyPlaylistImporter(PlaylistPageReader pages) {
        super(PlaylistType.SPOTIFY);
        this.pages = Objects.requireNonNull(pages);
    }

    @Override protected String canonicalUrl(String url) {
        return SpotifyLinks.canonical(url);
    }

    /** Read public metadata and expand it with a consistent same-playlist embed when available.
     * Public caps retain the known total; an unavailable embed leaves the valid page preview usable.
     */
    @Override protected RemotePlaylist extract(
            Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception {
        RemotePlaylist preview = SpotifyPlaylistMetadata.parse(
                playlist.url(), pages.read(playlist.url(), cancellation));
        cancellation.check();
        if (preview.countVerified()) return preview;
        try {
            return SpotifyPlaylistMetadata.expandWithEmbed(preview,
                    pages.read(SpotifyLinks.embed(playlist.url()), cancellation));
        } catch (IOException unavailable) {
            cancellation.check();
            if (unavailable instanceof ImportFailure failure
                    && failure.code() == ImportFailure.Code.SOURCE_FORMAT_CHANGED) throw failure;
            return preview;
        }
    }
}
