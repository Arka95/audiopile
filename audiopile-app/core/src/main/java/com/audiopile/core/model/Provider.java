package com.audiopile.core.model;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
/**
 * Identifies a playlist's provider independently of which importers are currently installed.
 *
 * <p>The constant name is also what the store persists as the playlist type, so constants must not be renamed.
 * Detection is purely syntactic (host name only) and never touches the network.
 */
public enum Provider {
    AMAZON, APPLE, SPOTIFY, YOUTUBE, UNKNOWN;

    private static final Set<String> AMAZON_HOSTS = Set.of(
            "music.amazon.in", "music.amazon.com", "music.amazon.co.uk", "music.amazon.de",
            "music.amazon.fr", "music.amazon.it", "music.amazon.es", "music.amazon.co.jp",
            "music.amazon.com.au", "music.amazon.ca", "music.amazon.com.br", "music.amazon.com.mx");

    /** Whether the host name belongs to one of the supported Amazon Music storefronts. */
    public static boolean isAmazonHost(String host) {
        return AMAZON_HOSTS.contains(String.valueOf(host).toLowerCase(Locale.ROOT));
    }

    /**
     * Detects a provider from a public HTTPS URL by host name, without performing network operations.
     * Resource-specific playlist URL rules remain the responsibility of each importer.
     *
     * @return the matching provider, or {@link #UNKNOWN} for a valid URL on an unrecognised host
     * @throws IllegalArgumentException if the URL is malformed, not HTTPS, has no host, or carries user info or a port
     */
    public static Provider detect(String url) {
        try {
            URI uri = new URI(url.strip());
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getPort() != -1) {
                throw new IllegalArgumentException("Use a direct public HTTPS playlist link.");
            }
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (isAmazonHost(host)) return AMAZON;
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
