package com.audiopile.core.importing.providers.spotify;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportIds;
import com.audiopile.core.model.Provider;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/** Spotify playlist URL validation and lossless IDs for Audiopile's portable store. */
public final class SpotifyLinks {
    private static final Pattern PATH = Pattern.compile(
            "/(?:intl-[a-zA-Z]{2}/|embed/)?playlist/([a-zA-Z0-9]{22})/?");
    private static final Pattern TRACK = Pattern.compile("spotify:track:([a-zA-Z0-9]{22})");

    private SpotifyLinks() {}

    /** Normalize direct Spotify playlist links while retaining the case-sensitive resource ID.
     * Tracking parameters, locale prefixes and embed paths resolve to one store URL.
     */
    public static String canonical(String text) {
        URI uri = URI.create(text.strip());
        Matcher path = PATH.matcher(uri.getPath() == null ? "" : uri.getPath());
        if (Provider.detect(text) != Provider.SPOTIFY || !path.matches()) {
            throw new IllegalArgumentException("Share a direct public Spotify playlist link.");
        }
        return "https://open.spotify.com/playlist/" + path.group(1);
    }

    /** Validate redirects against the original playlist identity, including its embed document.
     * Redirects cannot change host, protocol or the case-sensitive Spotify playlist ID.
     */
    public static String redirect(String original, String target) throws ImportFailure {
        String normalized = canonical(target);
        if (!canonical(original).equals(normalized)) {
            throw ImportFailure.sourceUnavailable("The playlist redirected to a different playlist.");
        }
        return URI.create(target).getPath().startsWith("/embed/") ? embed(normalized) : normalized;
    }

    static String embed(String url) {
        return canonical(url).replace("/playlist/", "/embed/playlist/");
    }

    static String playlistUri(String url) {
        String normalized = canonical(url);
        return "spotify:playlist:" + normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    /** Adapt a case-sensitive base62 track ID without collisions in case-folding store readers.
     * Lowercase hexadecimal preserves every original ID byte; the source URL retains the native ID.
     */
    static String trackId(String uri) {
        return ImportIds.providerTrackId(Provider.SPOTIFY, nativeTrackId(uri));
    }

    static String trackUrl(String uri) {
        return "https://open.spotify.com/track/" + nativeTrackId(uri);
    }

    private static String nativeTrackId(String uri) {
        Matcher track = TRACK.matcher(uri);
        if (!track.matches()) throw new IllegalArgumentException("The Spotify item is not a track.");
        return track.group(1);
    }
}
