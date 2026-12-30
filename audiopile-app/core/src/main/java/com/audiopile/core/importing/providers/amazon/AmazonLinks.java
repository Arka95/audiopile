package com.audiopile.core.importing.providers.amazon;

import com.audiopile.core.model.Provider;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Pattern;
/** Validate and canonicalize Amazon playlist and page links. */
public final class AmazonLinks {
    private static final Pattern PLAYLIST = Pattern.compile("/(?:user-playlists|playlists)/[^/]+/?");

    private AmazonLinks() {}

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
