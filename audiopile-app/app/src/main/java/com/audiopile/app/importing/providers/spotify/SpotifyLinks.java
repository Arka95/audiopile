package com.audiopile.app.importing.providers.spotify;

import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.ImportIds;
import com.audiopile.app.importing.PlaylistType;

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Spotify playlist URL validation and lossless IDs for Audiopile's portable catalog. */
public final class SpotifyLinks {
    private static final Pattern PATH = Pattern.compile(
            "/(?:intl-[a-zA-Z]{2}/|embed/)?playlist/([a-zA-Z0-9]{22})/?");
    private static final Pattern TRACK = Pattern.compile("spotify:track:([a-zA-Z0-9]{22})");

    private SpotifyLinks() {}

    /** Normalize direct Spotify playlist links while retaining the case-sensitive resource ID.
     * Tracking parameters, locale prefixes and embed paths resolve to one catalog URL.
     */
    public static String canonical(String text) {
        URI uri = URI.create(text.strip());
        Matcher path = PATH.matcher(uri.getPath() == null ? "" : uri.getPath());
        if (PlaylistType.detect(text) != PlaylistType.SPOTIFY || !path.matches()) {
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

    /** Adapt a case-sensitive base62 track ID without collisions in case-folding catalog readers.
     * Lowercase hexadecimal preserves every original ID byte; the source URL retains the native ID.
     */
    static String songId(String uri) {
        return ImportIds.providerSongId(PlaylistType.SPOTIFY, nativeTrackId(uri));
    }

    static String songUrl(String uri) {
        return "https://open.spotify.com/track/" + nativeTrackId(uri);
    }

    private static String nativeTrackId(String uri) {
        Matcher track = TRACK.matcher(uri);
        if (!track.matches()) throw new IllegalArgumentException("The Spotify item is not a track.");
        return track.group(1);
    }
}
