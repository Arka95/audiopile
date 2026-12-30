package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.IPlaylistPageReader;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
/**
 * Provider importer for public Apple Music playlists in the shared action chain.
 * It recognizes playlist links through {@link AppleMusicLinks}, downloads the public playlist page
 * with the injected reader and passes it to {@link ApplePlaylistMetadata}. It returns the Track
 * entries (title, artists, album, duration, CoverArt URL) as a {@link ProviderPlaylist}.
 */
public final class AppleMusicPlaylistImporter extends ProviderPlaylistImporter {
    private final IPlaylistPageReader pages;

    /**
     * Creates the importer for {@link Provider#APPLE}.
     * The reader fetches the playlist page HTML.
     */
    public AppleMusicPlaylistImporter(IPlaylistPageReader pages) {
        super(Provider.APPLE);
        this.pages = pages;
    }

    @Override protected String canonicalUrl(String url) {
        return AppleMusicLinks.canonical(url);
    }

    /**
     * Fetches the playlist page, honours cancellation, then parses its embedded server data.
     * Parsing raises an {@code ImportFailure} when the playlist data is absent or malformed.
     */
    @Override protected ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception {
        String html = pages.read(playlist.url(), cancellation);
        cancellation.check();
        return ApplePlaylistMetadata.parse(playlist.url(), html);
    }
}
