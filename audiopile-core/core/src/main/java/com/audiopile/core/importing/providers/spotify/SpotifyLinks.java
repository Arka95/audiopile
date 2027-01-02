package com.audiopile.core.importing.providers.spotify;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.model.Provider;
import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/**
 * Link helper for Spotify. It recognizes public playlist URLs on {@code open.spotify.com}
 * (plain, {@code /intl-xx/} locale-prefixed and {@code /embed/} paths with a 22-character base62
 * playlist id) and {@code spotify:track:} URIs. It returns the canonical playlist/embed URLs,
 * {@code spotify:playlist:} URIs, Track source URLs and stable Track ids, keeping the
 * case-sensitive Spotify ids intact.
 */
public final class SpotifyLinks {
    private static final Pattern AUDIO_PATH = Pattern.compile(
            "/(?:intl-[a-zA-Z]{2}/|embed/)?track/([a-zA-Z0-9]{22})/?");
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

    /** Returns the canonical {@code /track/<id>} URL of a link to one audio, or an empty string for any other link. */
    static String audio(String text) {
        String path = URI.create(text.strip()).getPath();
        Matcher track = AUDIO_PATH.matcher(path == null ? "" : path);
        return Provider.detect(text) == Provider.SPOTIFY && track.matches()
                ? "https://open.spotify.com/track/" + track.group(1) : "";
    }

    /** Returns the {@code spotify:track:<id>} URI of a canonical audio URL, the key of its data in the page. */
    static String audioUri(String canonicalAudio) {
        return "spotify:track:" + canonicalAudio.substring(canonicalAudio.lastIndexOf('/') + 1);
    }

    /** Validate redirects against the original playlist or audio identity, including a playlist's embed document.
     * Redirects cannot change host, protocol or the case-sensitive Spotify playlist ID.
     */
    public static String redirect(String original, String target) throws ImportFailure {
        String audio = audio(original);
        if (!audio.isEmpty()) {
            if (audio.equals(audio(target))) return audio;
            throw ImportFailure.sourceUnavailable("The audio link redirected somewhere else.");
        }
        String normalized = canonical(target);
        if (!canonical(original).equals(normalized)) {
            throw ImportFailure.sourceUnavailable("The playlist redirected to a different playlist.");
        }
        return URI.create(target).getPath().startsWith("/embed/") ? embed(normalized) : normalized;
    }

    /**
     * Builds the public embed-page URL ({@code /embed/playlist/<id>}) for a playlist link.
     * The embed page exposes a richer track list than the capped main page.
     */
    static String embed(String url) {
        return canonical(url).replace("/playlist/", "/embed/playlist/");
    }

    /**
     * Converts a playlist link to its {@code spotify:playlist:<id>} URI.
     * This is the key under which the page's JSON state stores the playlist entity.
     */
    static String playlistUri(String url) {
        String normalized = canonical(url);
        return "spotify:playlist:" + normalized.substring(normalized.lastIndexOf('/') + 1);
    }

    /** Adapt a case-sensitive base62 track ID without collisions in case-folding store readers.
     * Lowercase hexadecimal preserves every original ID byte; the source URL retains the native ID.
     */
    static String trackId(String uri) {
        return StableIds.providerTrackId(Provider.SPOTIFY, nativeTrackId(uri));
    }

    /**
     * Builds the public {@code open.spotify.com/track/<id>} URL from a {@code spotify:track:} URI.
     * Fails with {@link IllegalArgumentException} when the URI is not a track.
     */
    static String trackUrl(String uri) {
        return "https://open.spotify.com/track/" + nativeTrackId(uri);
    }

    /**
     * Extracts the 22-character base62 id from a {@code spotify:track:<id>} URI.
     * Anything else (episodes, local files, other item types) is rejected with
     * {@link IllegalArgumentException}.
     */
    private static String nativeTrackId(String uri) {
        Matcher track = TRACK.matcher(uri);
        if (!track.matches()) throw new IllegalArgumentException("The Spotify item is not a track.");
        return track.group(1);
    }
}
