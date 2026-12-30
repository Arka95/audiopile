package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.IPlaylistPageReader;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
/** Apple-specific importer delegates transport and adapts public metadata to canonical records. */
public final class AppleMusicPlaylistImporter extends ProviderPlaylistImporter {
    private final IPlaylistPageReader pages;

    public AppleMusicPlaylistImporter(IPlaylistPageReader pages) {
        super(Provider.APPLE);
        this.pages = pages;
    }

    @Override protected String canonicalUrl(String url) {
        return AppleMusicLinks.canonical(url);
    }

    @Override protected ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception {
        String html = pages.read(playlist.url(), cancellation);
        cancellation.check();
        return ApplePlaylistMetadata.parse(playlist.url(), html);
    }
}
