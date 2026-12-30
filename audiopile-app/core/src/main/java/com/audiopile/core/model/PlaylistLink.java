package com.audiopile.core.model;
/**
 * Immutable import request containing a source URL and its automatically detected provider type.
 *
 * @param url trimmed public HTTPS playlist address
 * @param type provider detected from the URL; must equal {@link Provider#detect(String)} of {@code url}
 */
public record PlaylistLink(String url, Provider type) {
    /** Creates a link, detecting the provider from the URL; throws {@link IllegalArgumentException} if the URL is not a public HTTPS link. */
    public PlaylistLink(String url) {
        this(url, Provider.detect(url));
    }

    /** Trims the URL and rejects a type that disagrees with it, so a link can never carry a mislabeled provider. */
    public PlaylistLink {
        url = url.strip();
        if (type != Provider.detect(url)) {
            throw new IllegalArgumentException("The playlist type does not match its URL.");
        }
    }
}
