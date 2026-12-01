package com.audiopile.app.importing;

import com.audiopile.app.importing.providers.amazon.AmazonLinks;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;

/** Identifies a playlist's provider independently of which importers are currently installed. */
public enum PlaylistType {
    AMAZON, APPLE, SPOTIFY, YOUTUBE, UNKNOWN;

    /** Detect a provider from a validated public HTTPS URL without performing network operations.
     * Resource-specific playlist URL rules remain the responsibility of each importer.
     */
    public static PlaylistType detect(String url) {
        try {
            URI uri = new URI(url.strip());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getPort() != -1) {
                throw new IllegalArgumentException("Use a direct public HTTPS playlist link.");
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (AmazonLinks.isAmazonPage(url.strip())) return AMAZON;
            if (host.equals("music.apple.com")) return APPLE;
            if (host.equals("open.spotify.com")) return SPOTIFY;
            if (Set.of("youtube.com", "www.youtube.com", "music.youtube.com",
                    "m.youtube.com", "youtu.be").contains(host)) return YOUTUBE;
            return UNKNOWN;
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("The playlist URL is invalid.", exception);
        }
    }
}
