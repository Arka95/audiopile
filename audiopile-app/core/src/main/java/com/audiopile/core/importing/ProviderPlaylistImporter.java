package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
/**
 * Template for provider importers. The final {@code canonical} and {@code importPlaylist} methods
 * enforce the common rules (the link matches this provider, the result describes the requested
 * playlist, cancellation is honored), while subclasses supply only URL normalization and the
 * provider-specific extraction, returning the shared portable playlist model.
 */
public abstract class ProviderPlaylistImporter implements IPlaylistImporter {
    private final Provider type;

    /** Creates an importer for the given provider type, which must not be null. */
    protected ProviderPlaylistImporter(Provider type) {
        this.type = java.util.Objects.requireNonNull(type);
    }

    /** Returns the provider this importer serves; the registry uses it as the dispatch key. */
    public final Provider type() { return type; }

    /**
     * Rejects links of another provider (IllegalArgumentException), then returns the link with the
     * provider's normalized URL from {@code canonicalUrl}.
     */
    @Override public final PlaylistLink canonical(PlaylistLink playlist) {
        if (playlist.type() != type) throw new IllegalArgumentException("The importer does not support this type.");
        return new PlaylistLink(canonicalUrl(playlist.url()), type);
    }

    /**
     * Checks cancellation before and after the provider-specific {@code extract}, and fails with
     * INVALID_INPUT if the result is missing or describes a different playlist than the canonical
     * request. Every implementation therefore returns the same portable playlist/Track model.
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

    /** Returns the provider-specific normalized form of a playlist URL; called only for links of this provider's type. */
    protected abstract String canonicalUrl(String url);
    /** Reads the playlist's name, Tracks and completeness from the provider for an already canonical link. */
    protected abstract ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception;
}
