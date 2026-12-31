package com.audiopile.core.enrichment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import com.audiopile.core.enrichment.IMetadataSource.Album;
import com.audiopile.core.enrichment.IMetadataSource.Recording;
import com.audiopile.core.enrichment.IMetadataSource.Release;
import com.audiopile.core.enrichment.MetadataMatcher.Reading;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** The matcher accepts a release only for the same song, artist, version and length, and prefers the original album. */
public class MetadataMatcherTest {
    private static final Release SATURATE = release("Saturate", "2002-08-27", "Breaking Benjamin", "Album");

    @Test public void uploadTitlesAreReadAsTitleAndArtist() {
        assertEquals("Water", first("Water (Official Audio)", "Breaking Benjamin - Topic").title());
        assertEquals(List.of("Breaking Benjamin"), first("Water", "Breaking Benjamin - Topic").artists());
        assertEquals("Tum Hi Ho", first("Tum Hi Ho (From \"Aashiqui 2\") Full Video Song", "Arijit Singh").title());
        assertEquals("Numb", first("Linkin Park - Numb [Official Music Video]", "<unknown>").title());
        assertEquals(List.of("Aashiqui 2 | Arijit Singh", "Aashiqui 2", "Arijit Singh"),
                first("Tum Hi Ho | Aashiqui 2 | Arijit Singh", "").artists());
        assertEquals("Intro (Part 2)", first("Intro (Part 2)", "Band").title());
        assertEquals(List.of(), MetadataMatcher.readings("Water", "<unknown>"));
    }

    @Test public void theEarliestOfficialAlbumByTheArtistIsChosen() {
        List<Release> releases = List.of(release("Water", "2001", "Breaking Benjamin", "Single"),
                release("Live Hits", "2000", "Breaking Benjamin", "Album", "Compilation"),
                release("Rock Mix", "2001", "Various Artists", "Album"),
                release("Saturate", "2012", "Breaking Benjamin", "Album"), SATURATE);

        assertEquals(SATURATE, find("Water", "Breaking Benjamin", 0, "", recording("Water", "", releases)));
    }

    @Test public void anAlbumAlreadyInTheFileDecidesTheRelease() {
        Release deluxe = release("Aurora (Deluxe Edition)", "2020", "Breaking Benjamin", "Album");

        assertEquals(deluxe, find("Water", "Breaking Benjamin", 0, "Aurora",
                recording("Water", "", List.of(SATURATE, deluxe))));
    }

    @Test public void uncertainRecordingsAreRejected() {
        List<Release> releases = List.of(SATURATE);
        assertNull(find("Water", "Another Band", 0, "", recording("Water", "", releases)));
        assertNull(find("Waters", "Breaking Benjamin", 0, "", recording("Water", "", releases)));
        assertNull(find("Water (Lo-Fi Mix)", "Breaking Benjamin", 0, "", recording("Water", "", releases)));
        assertNull(find("Water", "Breaking Benjamin", 0, "", recording("Water", "live, 2003", releases)));
        assertNull(find("Water", "Breaking Benjamin", 215_000, "", recording("Water", "", releases)));
        assertEquals(SATURATE, find("Water", "Breaking Benjamin", 203_000, "", recording("Water", "", releases)));
    }

    @Test public void theMostVotedGenreIsUsedWithTheArtistAsFallback() {
        Map<String, Integer> artist = Map.of("post-grunge", 9, "alternative metal", 12);
        assertEquals("Alternative Metal", MetadataMatcher.genre(new Album("Band", Map.of(), artist)));
        assertEquals("Post-Grunge", MetadataMatcher.genre(
                new Album("Band", Map.of("post-grunge", 2, "alternative rock", 2, "rock", 1), artist)));
        assertEquals("R&B", MetadataMatcher.genre(new Album("Band", Map.of("r&b", 1), artist)));
        assertEquals("", MetadataMatcher.genre(new Album("Various Artists", Map.of(), artist)));
    }

    private static Reading first(String title, String artist) {
        List<Reading> readings = MetadataMatcher.readings(title, artist);
        return readings.get(0);
    }

    private static Release find(String title, String artist, long millis, String album, Recording recording) {
        return MetadataMatcher.best(first(title, artist), millis, album, List.of(recording));
    }

    private static Recording recording(String title, String note, List<Release> releases) {
        return new Recording(title, note, 200_000, List.of("Breaking Benjamin"), releases);
    }

    private static Release release(String title, String date, String artist, String type, String... others) {
        return new Release(title, "Official", date, artist, title + date, type, List.of(others));
    }
}
