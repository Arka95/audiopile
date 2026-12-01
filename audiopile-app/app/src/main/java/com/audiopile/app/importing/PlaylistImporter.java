package com.audiopile.app.importing;

/** Template for provider importers: validate type/URL, extract metadata and honor cancellation. */
public abstract class PlaylistImporter implements PlaylistImport {
    private final PlaylistType type;

    protected PlaylistImporter(PlaylistType type) {
        this.type = java.util.Objects.requireNonNull(type);
    }

    public final PlaylistType type() { return type; }

    @Override public final Playlist canonical(Playlist playlist) {
        if (playlist.type() != type) throw new IllegalArgumentException("The importer does not support this type.");
        return new Playlist(canonicalUrl(playlist.url()), type);
    }

    /** Apply common request validation and cancellation around provider-specific metadata extraction.
     * Every implementation returns the same portable Audiopile playlist/track model.
     */
    @Override public final RemotePlaylist importPlaylist(
            Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception {
        cancellation.check();
        Playlist normalized = canonical(playlist);
        RemotePlaylist result = extract(normalized, cancellation);
        cancellation.check();
        if (result == null || !normalized.equals(result.source())) {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1,
                    "The importer returned metadata for a different playlist.");
        }
        return result;
    }

    protected abstract String canonicalUrl(String url);
    protected abstract RemotePlaylist extract(
            Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception;
}
