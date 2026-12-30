package com.audiopile.core.importing.providers.youtube;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.IPlaylistImporter;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import java.util.Objects;
/** Imports YouTube and YouTube Music playlist metadata into the unchanged shared action chain. */
public final class YouTubePlaylistImporter extends ProviderPlaylistImporter {
    private final IPlaylistImporter metadata;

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
