package com.audiopile.app.importing;

import com.audiopile.core.model.Provider;

/**
 * Identifies a playlist's provider independently of which importers are currently installed.
 *
 * <p>The constants and their names match core's {@link Provider}, which owns the detection rules; this enum stays
 * only because the app's Store and UI types still reference it and persist its names.
 */
public enum PlaylistType {
    AMAZON, APPLE, SPOTIFY, YOUTUBE, UNKNOWN;

    /**
     * Detects a provider from a public HTTPS URL by delegating to core's {@link Provider#detect}, so both sides
     * accept and reject exactly the same links. Throws {@link IllegalArgumentException} for malformed URLs.
     */
    public static PlaylistType detect(String url) {
        return valueOf(Provider.detect(url).name());
    }
}
