package com.audiopile.core.importing.providers.spotify;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.IPlaylistPageReader;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.Objects;
/**
 * Provider importer for public Spotify playlists in the shared action chain.
 * It recognizes playlist links through {@link SpotifyLinks}, reads the public playlist page and,
 * when the page only shows a capped preview, the matching embed page. It returns the Track
 * entries (title, artists, album, duration, CoverArt URL) as a {@link ProviderPlaylist} with an
 * explicit completeness flag.
 */
public final class SpotifyPlaylistImporter extends ProviderPlaylistImporter {
    private final IPlaylistPageReader pages;

    /**
     * Creates the importer for {@link Provider#SPOTIFY} around the given page reader.
     * The reader is required (null fails fast) and fetches both playlist and embed pages.
     */
    public SpotifyPlaylistImporter(IPlaylistPageReader pages) {
        super(Provider.SPOTIFY);
        this.pages = Objects.requireNonNull(pages);
    }

    @Override protected String canonicalUrl(String url) {
        return SpotifyLinks.canonical(url);
    }

    @Override protected LinkType linkType(String url) {
        return SpotifyLinks.audio(url).isEmpty() ? LinkType.PLAYLIST : LinkType.AUDIO;
    }

    @Override protected String canonicalAudioUrl(String url) {
        return SpotifyLinks.audio(url);
    }

    /** Reads the track's public page, which holds the same kind of data as a playlist page. */
    @Override protected ProviderTrack extractAudio(String url, ICancellation cancellation) throws Exception {
        return SpotifyPlaylistMetadata.parseAudio(url, pages.read(url, cancellation));
    }

    /** Read public metadata and expand it with a consistent same-playlist embed when available.
     * Public caps retain the known total; an unavailable embed leaves the valid page preview usable.
     */
    @Override protected ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception {
        ProviderPlaylist preview = SpotifyPlaylistMetadata.parse(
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
