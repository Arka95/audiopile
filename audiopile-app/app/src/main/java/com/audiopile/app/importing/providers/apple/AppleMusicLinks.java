package com.audiopile.app.importing.providers.apple;

import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.PlaylistType;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

/** Pure Apple playlist URL rules shared by metadata adaptation and HTTP redirect validation. */
public final class AppleMusicLinks {
    private static final Pattern PATH = Pattern.compile(
            "/[a-zA-Z]{2}/playlist/(?:[^/]+/)?(pl\\.[a-zA-Z0-9-]+)/?");

    private AppleMusicLinks() {}

    public static String canonical(String text) {
        try {
            URI uri = new URI(text.strip());
            if (PlaylistType.detect(text) != PlaylistType.APPLE || !PATH.matcher(uri.getPath()).matches()) {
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

    static String playlistId(String url) {
        String path = URI.create(url).getPath().replaceAll("/$", "");
        return path.substring(path.lastIndexOf('/') + 1);
    }
}
