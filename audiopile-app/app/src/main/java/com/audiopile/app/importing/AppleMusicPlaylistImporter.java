package com.audiopile.app.importing;

/** Apple-specific importer delegates transport and adapts public metadata to canonical records. */
public final class AppleMusicPlaylistImporter extends PlaylistImporter {
    private final PlaylistPageReader pages;

    public AppleMusicPlaylistImporter(PlaylistPageReader pages) {
        super(PlaylistType.APPLE);
        this.pages = pages;
    }

    @Override protected String canonicalUrl(String url) {
        return AppleMusicLinks.canonical(url);
    }

    @Override protected RemotePlaylist extract(
            Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception {
        String html = pages.read(playlist.url(), cancellation);
        cancellation.check();
        return ApplePlaylistMetadata.parse(playlist.url(), html);
    }
}
