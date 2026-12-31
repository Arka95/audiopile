package com.audiopile.core.importing.providers.amazon;

import com.audiopile.core.model.Provider;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/**
 * Link helper for Amazon Music. It accepts only HTTPS playlist URLs on an Amazon Music host
 * ({@code /playlists/<id>} or {@code /user-playlists/<id>}, no credentials or port) and returns
 * the canonical form with a trailing slash, query and fragment removed. It also tells whether any
 * URL is an Amazon page, which the importer uses to restrict browser navigation.
 */
public final class AmazonLinks {
    private static final Pattern PLAYLIST = Pattern.compile("/(?:user-playlists|playlists)/[^/]+/?");
    private static final Pattern AUDIO = Pattern.compile("/(?:tracks|songs)/([A-Z0-9]{10})/?");
    private static final Pattern ALBUM_AUDIO = Pattern.compile("(?:^|&)trackAsin=([A-Z0-9]{10})(?:&|$)");

    private AmazonLinks() {}

    /**
     * Validates a shared Amazon Music playlist URL and rebuilds it as {@code https://host/path}.
     * The host is lower-cased and must pass {@link Provider#isAmazonHost}; anything else raises
     * {@link IllegalArgumentException}.
     */
    public static String canonical(String text) {
        try {
            URI uri = new URI(text.strip());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !Provider.isAmazonHost(host)
                    || uri.getRawUserInfo() != null || uri.getPort() != -1
                    || !PLAYLIST.matcher(uri.getPath()).matches()) {
                throw new IllegalArgumentException("Share a direct public Amazon Music playlist link.");
            }
            return new URI("https", host, uri.getPath().replaceAll("/$", ""), null).toASCIIString();
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("The shared playlist link is invalid.", exception);
        }
    }

    /**
     * Returns the 10-character audio id (ASIN) of a track link or of an album link that names one track,
     * or an empty string when the URL points to anything else.
     */
    static String audioId(String text) {
        URI uri = URI.create(text.strip());
        String path = uri.getPath() == null ? "" : uri.getPath();
        Matcher track = AUDIO.matcher(path);
        if (track.matches()) return track.group(1);
        Matcher album = ALBUM_AUDIO.matcher(uri.getRawQuery() == null ? "" : uri.getRawQuery());
        return path.startsWith("/albums/") && album.find() ? album.group(1) : "";
    }

    /** Rebuilds an audio link as {@code https://host/tracks/<id>} on its own regional host; other links are rejected. */
    static String canonicalAudio(String text) {
        String id = audioId(text);
        if (id.isEmpty() || !isAmazonPage(text.strip())) {
            throw new IllegalArgumentException("Share a direct public Amazon Music audio link.");
        }
        return "https://" + URI.create(text.strip()).getHost().toLowerCase(Locale.ROOT) + "/tracks/" + id;
    }

    /**
     * Tells whether a URL is an HTTPS page on an Amazon Music host, whatever its path.
     * Used as the browser navigation allow-list and redirect check; unparsable URLs give false.
     */
    public static boolean isAmazonPage(String text) {
        try {
            URI uri = new URI(text);
            return "https".equalsIgnoreCase(uri.getScheme())
                    && Provider.isAmazonHost(uri.getHost());
        } catch (URISyntaxException exception) {
            return false;
        }
    }
}
