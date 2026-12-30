package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
/** Template for provider importers: validate type/URL, extract metadata and honor cancellation. */
public abstract class ProviderPlaylistImporter implements IPlaylistImporter {
    private final Provider type;

    protected ProviderPlaylistImporter(Provider type) {
        this.type = java.util.Objects.requireNonNull(type);
    }

    public final Provider type() { return type; }

    @Override public final PlaylistLink canonical(PlaylistLink playlist) {
        if (playlist.type() != type) throw new IllegalArgumentException("The importer does not support this type.");
        return new PlaylistLink(canonicalUrl(playlist.url()), type);
    }

    /** Apply common request validation and cancellation around provider-specific metadata extraction.
     * Every implementation returns the same portable Audiopile playlist/track model.
     */
    @Override public final ProviderPlaylist importPlaylist(
            PlaylistLink playlist, ICancellation cancellation) throws Exception {
        cancellation.check();
        PlaylistLink normalized = canonical(playlist);
        ProviderPlaylist result = extract(normalized, cancellation);
        cancellation.check();
        if (result == null || !normalized.equals(result.source())) {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1,
                    "The importer returned metadata for a different playlist.");
        }
        return result;
    }

    protected abstract String canonicalUrl(String url);
    protected abstract ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception;
}
