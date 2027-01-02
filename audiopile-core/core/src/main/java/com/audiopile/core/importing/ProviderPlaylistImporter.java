package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.SharedLink;
/**
 * Template for provider importers. The final {@code canonical} and {@code importPlaylist} methods
 * enforce the common rules (the link matches this provider, the result describes the requested
 * playlist, cancellation is honored), while subclasses supply only URL normalization and the
 * provider-specific extraction, returning the shared portable playlist model.
 *
 * <p>The subclass also decides whether a link is a playlist or one audio. Providers that support audio links override
 * {@code linkType}, {@code canonicalAudioUrl} and {@code extractAudio}; the defaults accept playlists only.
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

    /** Rejects links of another provider, asks the subclass for the link's type and returns that type's canonical URL. */
    @Override public final SharedLink classify(String url) {
        if (Provider.detect(url) != type) throw new IllegalArgumentException("The importer does not support this type.");
        String text = url.strip();
        LinkType kind = linkType(text);
        return new SharedLink(kind == LinkType.AUDIO ? canonicalAudioUrl(text) : canonicalUrl(text), type, kind);
    }

    /**
     * Reads one audio's data through {@code extractAudio}, checking cancellation before and after. The link must be an
     * audio link of this provider, and the result must have an ID and a title, otherwise INVALID_INPUT is reported.
     */
    @Override public final ProviderTrack importAudio(SharedLink audio, ICancellation cancellation) throws Exception {
        cancellation.check();
        SharedLink normalized = classify(audio.url());
        if (normalized.type() != LinkType.AUDIO) throw new IllegalArgumentException("The link is not one audio.");
        ProviderTrack result = extractAudio(normalized.url(), cancellation);
        cancellation.check();
        if (result == null || result.trackId().isBlank() || result.title().isBlank()) {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "The importer returned no audio data.");
        }
        return result;
    }

    /** Decides from the URL alone whether a link of this provider is a playlist or one audio; the default is a playlist. */
    protected LinkType linkType(String url) { return LinkType.PLAYLIST; }

    /** Returns the normalized form of an audio URL; called only when {@code linkType} answered AUDIO. */
    protected String canonicalAudioUrl(String url) {
        throw new IllegalArgumentException("Audio links are not supported for this provider.");
    }

    /**
     * Reads the Track behind an already canonical audio URL. Its ID must have the same form as in this provider's
     * playlists, because that ID is what finds audio already in the library.
     */
    protected ProviderTrack extractAudio(String url, ICancellation cancellation) throws Exception {
        throw new IllegalArgumentException("Audio links are not supported for this provider.");
    }

    /** Returns the provider-specific normalized form of a playlist URL; called only for links of this provider's type. */
    protected abstract String canonicalUrl(String url);
    /** Reads the playlist's name, Tracks and completeness from the provider for an already canonical link. */
    protected abstract ProviderPlaylist extract(
            PlaylistLink playlist, ICancellation cancellation) throws Exception;
}
