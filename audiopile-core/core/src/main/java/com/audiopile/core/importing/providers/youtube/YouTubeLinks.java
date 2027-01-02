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
        String id = listId(uri);
        if (id == null || !id.matches("[A-Za-z0-9_-]{2,128}")) {
            throw new IllegalArgumentException("Use a YouTube playlist link containing list=.");
        }
        return "https://www.youtube.com/playlist?list=" + id;
    }

    /** Returns the decoded {@code list} value of the query, or null when there is none; two values are ambiguous and rejected. */
    private static String listId(URI uri) {
        String id = null;
        if (uri.getRawQuery() == null) return null;
        for (String part : uri.getRawQuery().split("&")) {
            String[] pair = part.split("=", 2);
            if (pair.length != 2 || !decode(pair[0]).equals("list")) continue;
            if (id != null) throw new IllegalArgumentException("The playlist link contains multiple list values.");
            id = decode(pair[1]);
        }
        return id;
    }

    /**
     * Returns the canonical video URL when the link means one audio, or an empty string when it means a playlist.
     * A video link means one audio unless it also names a playlist. YouTube adds two kinds of list to a video by
     * itself, and those are ignored: automatic mixes ({@code RD...}, except the published {@code RDCLAK...}
     * playlists) and the private Liked and Watch later lists, which nobody else can open.
     */
    static String audio(String text) {
        String video;
        try {
            video = canonicalVideo(text);
        } catch (IllegalArgumentException notVideo) {
            return "";
        }
        String list = listId(URI.create(text.strip()));
        boolean added = list != null && (list.startsWith("RD") && !list.startsWith("RDCLAK")
                || Set.of("LL", "LM", "WL").contains(list));
        return list == null || added ? video : "";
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

    /**
     * Builds the address of a video's 320x180 thumbnail. Unlike the signed thumbnail addresses in YouTube's pages,
     * which return WebP, it returns a JPEG that core can decode, and it exists for every public video.
     */
    public static String coverArt(String id) {
        return "https://i.ytimg.com/vi/" + videoId(id) + "/mqdefault.jpg";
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
