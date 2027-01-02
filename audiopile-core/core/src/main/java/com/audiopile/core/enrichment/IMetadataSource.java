package com.audiopile.core.enrichment;

import java.util.List;
import java.util.Map;

/** A music catalogue that can be searched by title and artist. */
interface IMetadataSource {
    /** One recorded performance; {@code millis} is 0 when the catalogue has no length. */
    record Recording(String title, String note, long millis, List<String> artists, List<Release> releases) {}
    /** One release holding a recording. {@code groupId} identifies the album across its editions. */
    record Release(String title, String status, String date, String artist, String groupId, String type,
            List<String> otherTypes) {}
    /** The credited artist of an album, with the genres and their vote counts for the album and for that artist. */
    record Album(String artist, Map<String, Integer> genres, Map<String, Integer> artistGenres) {}

    /** Returns recordings whose title resembles {@code title} by any of {@code artists}; empty when there are none. */
    List<Recording> recordings(String title, List<String> artists) throws SourceUnavailableException, InterruptedException;

    /** Returns the details of an album found in a recording's releases. */
    Album album(String groupId) throws SourceUnavailableException, InterruptedException;

    /** Returns the address of the album's front cover; the address may turn out to hold no picture. */
    String coverArtUrl(String groupId);
}
