package com.audiopile.core.model;

/**
 * A supported link in its canonical form, with the provider it belongs to and what it points to.
 *
 * @param url canonical public HTTPS address
 * @param provider provider of the link; must equal {@link Provider#detect(String)} of {@code url}
 * @param type whether the link is a playlist or one audio
 */
public record SharedLink(String url, Provider provider, LinkType type) {
    /** Rejects a provider that disagrees with the URL, so a link can never be sent to the wrong importer. */
    public SharedLink {
        if (provider != Provider.detect(url)) {
            throw new IllegalArgumentException("The link provider does not match its URL.");
        }
    }

    /** Returns this link as a playlist request; an audio link fails with {@link IllegalArgumentException}. */
    public PlaylistLink playlist() {
        if (type != LinkType.PLAYLIST) throw new IllegalArgumentException("The link is not a playlist.");
        return new PlaylistLink(url, provider);
    }
}
