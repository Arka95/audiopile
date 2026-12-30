package com.audiopile.core.importing.providers.youtube;

import com.audiopile.core.model.StableIds;
import com.audiopile.core.model.Provider;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
/**
 * Link helper for YouTube and YouTube Music. It recognizes playlist URLs ({@code /playlist},
 * {@code /watch} and {@code /embed/videoseries} carrying {@code list=}, plus {@code youtu.be}
 * short links with {@code list=}) and single-video URLs ({@code watch?v=}, {@code youtu.be/ID}).
 * It returns canonical playlist/video URLs and stable Track ids, keeping the case-sensitive
 * playlist and 11-character video identifiers unchanged. Invalid input raises
 * {@link IllegalArgumentException}.
 */
public final class YouTubeLinks {
    private YouTubeLinks() {}

    /** Normalize Music, standard and playlist-context video links to one playlist identity.
     * A provider homepage or standalone video must supply an explicit playlist list parameter.
     */
    public static String canonical(String text) {
        URI uri = URI.create(text.strip());
        String path = uri.getPath() == null ? "" : uri.getPath();
        boolean playlistPath = Set.of("/playlist", "/playlist/", "/watch", "/embed/videoseries").contains(path);
        boolean shortVideo = "youtu.be".equalsIgnoreCase(uri.getHost()) && path.matches("/[A-Za-z0-9_-]{11}/?");
        if (Provider.detect(text) != Provider.YOUTUBE || (!playlistPath && !shortVideo)) {
            throw new IllegalArgumentException("Use a YouTube playlist link containing list=.");
        }
        String id = null;
        // Scan the raw query for exactly one list=<id>; duplicates are ambiguous and rejected.
        if (uri.getRawQuery() != null) {
            for (String part : uri.getRawQuery().split("&")) {
                String[] pair = part.split("=", 2);
                if (pair.length != 2 || !decode(pair[0]).equals("list")) continue;
                if (id != null) throw new IllegalArgumentException("The playlist link contains multiple list values.");
                id = decode(pair[1]);
            }
        }
        if (id == null || !id.matches("[A-Za-z0-9_-]{2,128}")) {
            throw new IllegalArgumentException("Use a YouTube playlist link containing list=.");
        }
        return "https://www.youtube.com/playlist?list=" + id;
    }

    /**
     * Extracts the raw playlist id from any supported playlist link.
     * It canonicalizes first (so validation errors are raised there) and slices after {@code list=}.
     */
    static String playlistId(String url) {
        String normalized = canonical(url);
        return normalized.substring(normalized.indexOf("list=") + 5);
    }

    /**
     * Builds the stable Track id for a YouTube video from its 11-character video id.
     * The id is validated by {@code videoId} and namespaced under the YouTube provider.
     */
    public static String trackId(String id) {
        return StableIds.providerTrackId(Provider.YOUTUBE, videoId(id));
    }

    /**
     * Builds the canonical {@code https://www.youtube.com/watch?v=} URL for a validated video id.
     * Fails with {@link IllegalArgumentException} when the id is not 11 URL-safe characters.
     */
    static String trackUrl(String id) {
        return "https://www.youtube.com/watch?v=" + videoId(id);
    }

    /** Normalize native IDs and supported watch/short links without changing case-sensitive IDs.
     * Source selection and retry exclusions share this identity rather than signed CDN URLs.
     */
    public static String canonicalVideo(String value) {
        String id = value.strip();
        if (!id.matches("[A-Za-z0-9_-]{11}")) {
            URI uri = URI.create(id);
            if (!"https".equals(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getPort() != -1) {
                throw new IllegalArgumentException("Use an HTTPS YouTube video link.");
            }
            if ("youtu.be".equals(uri.getHost())) {
                id = uri.getPath().substring(1);
            } else if (Set.of("youtube.com", "www.youtube.com", "music.youtube.com", "m.youtube.com")
                    .contains(String.valueOf(uri.getHost())) && "/watch".equals(uri.getPath())) {
                // Watch links carry the video id in the v= query parameter.
                id = "";
                for (String part : String.valueOf(uri.getRawQuery()).split("&")) {
                    String[] pair = part.split("=", 2);
                    if (pair.length == 2 && pair[0].equals("v")) {
                        id = decode(pair[1]);
                        break;
                    }
                }
            } else {
                throw new IllegalArgumentException("Use a single YouTube video link.");
            }
        }
        return trackUrl(id);
    }

    /**
     * Validates a bare video id against {@code [A-Za-z0-9_-]{11}} and returns it unchanged.
     * Rejects anything else so URLs or signed CDN strings never become Track identities.
     */
    private static String videoId(String id) {
        if (!id.matches("[A-Za-z0-9_-]{11}")) {
            throw new IllegalArgumentException("The YouTube video identifier is invalid.");
        }
        return id;
    }

    /**
     * Percent-decodes one raw query component as UTF-8.
     * The checked charset-name exception cannot occur for UTF-8 and is rethrown as unchecked.
     */
    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
