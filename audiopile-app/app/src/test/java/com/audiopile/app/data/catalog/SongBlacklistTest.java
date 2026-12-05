package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.*;

/** Exclusions persist across devices and use the same provider-aware identity rules as downloads. */
public class SongBlacklistTest {
    @Test public void idsRoundTripWithoutBlockingDifferentRecordingsWithTheSameTitle() throws Exception {
        SongBlacklist blacklist = new SongBlacklist("");
        blacklist.add(track("spotify:one", "Title", "Artist"));
        blacklist.add(track("spotify:one", "Title", "Artist"));
        SongBlacklist reloaded = new SongBlacklist(blacklist.text());
        assertTrue(reloaded.contains(track("SPOTIFY:ONE", "Renamed", "Other")));
        assertFalse(reloaded.contains(track("spotify:two", "Title", "Artist")));
        assertEquals(1, CsvCodec.read(reloaded.text()).size());
    }

    @Test public void metadataOnlyExclusionMatchesNewIdsAndCsvQuotingSurvives() throws Exception {
        SongBlacklist blacklist = new SongBlacklist("");
        blacklist.add(track("", "Song, \"Live\"\nPart 2", "Artist"));
        SongBlacklist reloaded = new SongBlacklist(blacklist.text());
        assertTrue(reloaded.contains(track("new-id", "Song, \"Live\"\nPart 2", "artist")));
        assertFalse(reloaded.contains(track("new-id", "Other", "Artist")));
    }

    @Test public void malformedExclusionsFailClosed() {
        assertThrows(IOException.class, () -> new SongBlacklist("wrong,headers\nbad,data\n"));
        assertThrows(IOException.class, () -> new SongBlacklist("song_id,song_title,artist_name\n,,Artist\n"));
    }

    private static RemoteTrack track(String id, String title, String artist) {
        return new RemoteTrack(id, title, artist, "", 0, -1, "");
    }
}
