package com.audiopile.app.importing.providers.amazon;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Validate and canonicalize Amazon playlist and page links. */
public final class AmazonLinks {
    private static final Set<String> HOSTS = Set.of(
            "music.amazon.in", "music.amazon.com", "music.amazon.co.uk", "music.amazon.de",
            "music.amazon.fr", "music.amazon.it", "music.amazon.es", "music.amazon.co.jp",
            "music.amazon.com.au", "music.amazon.ca", "music.amazon.com.br", "music.amazon.com.mx");
    private static final Pattern PLAYLIST = Pattern.compile("/(?:user-playlists|playlists)/[^/]+/?");

    private AmazonLinks() {}

    public static String canonical(String text) {
        try {
            URI uri = new URI(text.strip());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !HOSTS.contains(host)
                    || uri.getRawUserInfo() != null || uri.getPort() != -1
                    || !PLAYLIST.matcher(uri.getPath()).matches()) {
                throw new IllegalArgumentException("Share a direct public Amazon Music playlist link.");
            }
            return new URI("https", host, uri.getPath().replaceAll("/$", ""), null).toASCIIString();
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("The shared playlist link is invalid.", exception);
        }
    }

    public static boolean isAmazonPage(String text) {
        try {
            URI uri = new URI(text);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && HOSTS.contains(String.valueOf(uri.getHost()).toLowerCase(Locale.ROOT));
        } catch (URISyntaxException exception) {
            return false;
        }
    }
}
