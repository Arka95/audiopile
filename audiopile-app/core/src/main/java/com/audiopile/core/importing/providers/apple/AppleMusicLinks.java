package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.Provider;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/**
 * Link helper for Apple Music. It recognizes public playlist URLs of the form
 * {@code music.apple.com/<country>/playlist/[<slug>/]pl.<id>} and returns the canonical HTTPS URL
 * (slug kept, trailing slash, query and fragment dropped) and the {@code pl.} playlist
 * id. It is also used to validate that an HTTP redirect still points at the same playlist.
 */
public final class AppleMusicLinks {
    private static final Pattern SONG = Pattern.compile("/([a-zA-Z]{2})/song/(?:[^/]+/)?(\\d+)/?");
    private static final Pattern ALBUM = Pattern.compile("/([a-zA-Z]{2})/album/.+");
    private static final Pattern ALBUM_SONG = Pattern.compile("(?:^|&)i=(\\d+)(?:&|$)");
    private static final String LOOKUP = "https://itunes.apple.com/lookup?";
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

    /**
     * Returns the canonical {@code https://music.apple.com/<country>/song/<id>} form of a link to one audio
     * (a song page, or an album page with {@code ?i=<id>}), or an empty string for any other link.
     */
    static String audio(String text) {
        URI uri = URI.create(text.strip());
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (Provider.detect(text) != Provider.APPLE) return "";
        Matcher song = SONG.matcher(path);
        if (song.matches()) return songUrl(song.group(1), song.group(2));
        Matcher album = ALBUM.matcher(path);
        Matcher id = ALBUM_SONG.matcher(uri.getRawQuery() == null ? "" : uri.getRawQuery());
        return album.matches() && id.find() ? songUrl(album.group(1), id.group(1)) : "";
    }

    private static String songUrl(String country, String id) {
        return "https://music.apple.com/" + country.toLowerCase(Locale.ROOT) + "/song/" + id;
    }

    /** Returns the numeric id at the end of a canonical audio URL. */
    static String audioId(String canonicalAudio) {
        return canonicalAudio.substring(canonicalAudio.lastIndexOf('/') + 1);
    }

    /** Builds the public iTunes lookup address, which returns one audio's data as JSON, for a canonical audio URL. */
    static String lookup(String canonicalAudio) {
        return lookup(canonicalAudio, List.of(audioId(canonicalAudio)));
    }

    /** Builds the lookup address for several numeric ids, in the store of the canonical URL's country. */
    static String lookup(String canonicalUrl, List<String> ids) {
        String country = URI.create(canonicalUrl).getPath().substring(1, 3);
        return LOOKUP + "id=" + String.join(",", ids) + "&country=" + country;
    }

    /** Permit a redirect only within the same public Apple playlist identity; a lookup address may not change at all.
     * Host, protocol and resource validation are reused from the canonical URL rules.
     */
    public static String redirect(String original, String target) throws ImportFailure {
        if (original.startsWith(LOOKUP)) {
            if (original.equals(target)) return target;
            throw ImportFailure.sourceUnavailable("The audio lookup redirected somewhere else.");
        }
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
