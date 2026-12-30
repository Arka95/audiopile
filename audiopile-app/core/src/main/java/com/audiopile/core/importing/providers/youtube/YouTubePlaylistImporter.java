package com.audiopile.core.importing.providers.youtube;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.IPlaylistImporter;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import java.util.Objects;
/**
 * Provider importer for YouTube and YouTube Music playlists in the shared action chain.
 * It recognizes playlist links through {@link YouTubeLinks} (any URL with a {@code list=} value)
 * and delegates the actual page/API reading to an injected {@link IPlaylistImporter}.
 * It returns the Track entries (title, artists, duration and per-video identity) as a
 * {@link ProviderPlaylist}.
 */
public final class YouTubePlaylistImporter extends ProviderPlaylistImporter {
    private final IPlaylistImporter metadata;

    /**
     * Creates the importer for {@link Provider#YOUTUBE} around the given metadata reader.
     * The reader is required (null fails fast) and is used for every extraction.
     */
    public YouTubePlaylistImporter(IPlaylistImporter metadata) {
        super(Provider.YOUTUBE);
        this.metadata = Objects.requireNonNull(metadata);
    }

    @Override protected String canonicalUrl(String url) {
        return YouTubeLinks.canonical(url);
    }

    /** Request typed playlist metadata through the injected, owned extraction boundary.
     * NewPipe supplies the same attributed tracks and explicit completeness flags as other providers.
     */
    @Override protected ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception {
        return metadata.importPlaylist(playlist, cancellation);
    }
}
