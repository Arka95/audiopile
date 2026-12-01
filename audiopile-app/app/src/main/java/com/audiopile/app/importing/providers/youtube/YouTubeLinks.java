package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.ImportIds;
import com.audiopile.app.importing.PlaylistType;

import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Validates YouTube/Music playlist URLs and preserves case-sensitive playlist/video identities. */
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
        if (PlaylistType.detect(text) != PlaylistType.YOUTUBE || (!playlistPath && !shortVideo)) {
            throw new IllegalArgumentException("Use a YouTube playlist link containing list=.");
        }
        String id = null;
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

    static String playlistId(String url) {
        String normalized = canonical(url);
        return normalized.substring(normalized.indexOf("list=") + 5);
    }

    static String songId(String id) {
        return ImportIds.providerSongId(PlaylistType.YOUTUBE, videoId(id));
    }

    static String songUrl(String id) {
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
        return songUrl(id);
    }

    private static String videoId(String id) {
        if (!id.matches("[A-Za-z0-9_-]{11}")) {
            throw new IllegalArgumentException("The YouTube video identifier is invalid.");
        }
        return id;
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
