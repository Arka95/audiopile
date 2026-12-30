package com.audiopile.core.store;

import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import org.junit.Test;

import static org.junit.Assert.*;
/** Exclusions persist across devices and use the same provider-aware identity rules as downloads. */
public class TrackBlacklistTest {
    @Test public void idsRoundTripWithoutBlockingDifferentRecordingsWithTheSameTitle() throws Exception {
        TrackBlacklist blacklist = new TrackBlacklist("");
        blacklist.add(track("spotify:one", "Title", "Artist"));
        blacklist.add(track("spotify:one", "Title", "Artist"));
        TrackBlacklist reloaded = new TrackBlacklist(blacklist.text());
        assertTrue(reloaded.contains(track("SPOTIFY:ONE", "Renamed", "Other")));
        assertFalse(reloaded.contains(track("spotify:two", "Title", "Artist")));
        assertEquals(1, CsvCodec.read(reloaded.text()).size());
    }

    @Test public void metadataOnlyExclusionMatchesNewIdsAndCsvQuotingSurvives() throws Exception {
        TrackBlacklist blacklist = new TrackBlacklist("");
        blacklist.add(track("", "Song, \"Live\"\nPart 2", "Artist"));
        TrackBlacklist reloaded = new TrackBlacklist(blacklist.text());
        assertTrue(reloaded.contains(track("new-id", "Song, \"Live\"\nPart 2", "artist")));
        assertFalse(reloaded.contains(track("new-id", "Other", "Artist")));
    }

    @Test public void malformedExclusionsFailClosed() {
        assertThrows(IOException.class, () -> new TrackBlacklist("wrong,headers\nbad,data\n"));
        assertThrows(IOException.class, () -> new TrackBlacklist("song_id,song_title,artist_name\n,,Artist\n"));
    }

    private static ProviderTrack track(String id, String title, String artist) {
        return new ProviderTrack(id, title, artist, "", 0, -1, "");
    }
}
