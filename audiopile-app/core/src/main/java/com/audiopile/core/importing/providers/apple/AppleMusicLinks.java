package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.Provider;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;
/**
 * Link helper for Apple Music. It recognizes public playlist URLs of the form
 * {@code music.apple.com/<country>/playlist/[<slug>/]pl.<id>} and returns the canonical HTTPS URL
 * (slug kept, trailing slash, query and fragment dropped) and the {@code pl.} playlist
 * id. It is also used to validate that an HTTP redirect still points at the same playlist.
 */
public final class AppleMusicLinks {
    private static final Pattern PATH = Pattern.compile(
            "/[a-zA-Z]{2}/playlist/(?:[^/]+/)?(pl\\.[a-zA-Z0-9-]+)/?");

    private AppleMusicLinks() {}

    /**
     * Validates an Apple Music playlist URL and rebuilds it as {@code https://music.apple.com/<path>}.
     * The provider and path pattern must match, otherwise {@link IllegalArgumentException} is raised.
     */
    public static String canonical(String text) {
        try {
            URI uri = new URI(text.strip());
            if (Provider.detect(text) != Provider.APPLE || !PATH.matcher(uri.getPath()).matches()) {
                throw new IllegalArgumentException("Share a direct public Apple Music playlist link.");
            }
            return new URI("https", "music.apple.com", uri.getPath().replaceAll("/$", ""), null)
                    .toASCIIString();
        } catch (URISyntaxException exception) {
            throw new IllegalArgumentException("The Apple Music playlist link is invalid.", exception);
        }
    }

    /** Permit a redirect only within the same public Apple playlist identity.
     * Host, protocol and resource validation are reused from the canonical URL rules.
     */
    public static String redirect(String original, String target) throws ImportFailure {
        String normalized = canonical(target);
        if (!playlistId(normalized).equals(playlistId(original))) {
            throw ImportFailure.sourceUnavailable("The playlist redirected to a different playlist.");
        }
        return normalized;
    }

    /**
     * Returns the {@code pl.<id>} playlist id, which is the last path segment of the canonical URL.
     * It is the key used to select the right header and track section in the page data.
     */
    static String playlistId(String url) {
        String path = URI.create(url).getPath().replaceAll("/$", "");
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
