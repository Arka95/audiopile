package com.audiopile.app.recommendations;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.model.PlaylistEntry;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class OnlineRecommenderTest {
    private static OnlineSong upload(String id, String name, String channel) {
        return new OnlineSong("https://www.youtube.com/watch?v=" + id, name, channel, 200);
    }

    private static LibraryTrack track(String path, String title, String artist) {
        return new LibraryTrack(path, artist + " - " + title, path, title, artist, 1, 1);
    }

    @Test public void excludesLibrarySongsByVideoIdAndByTitleArtist() {
        Map<String, List<OnlineSong>> related = Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Owned By Id", "Someone"),
                upload("BBBBBBBBBBB", "Coldplay - Yellow (Official Video)", "Coldplay"),
                upload("CCCCCCCCCCC", "Fix You", "Coldplay - Topic")));
        List<LibraryTrack> library = List.of(
                track("../Music/x [AAAAAAAAAAA] [sig].m4a", "Whatever", "Other"),
                track("../Music/yellow.mp3", "Yellow", "Coldplay"));

        List<OnlineSong> ranked = OnlineRecommender.rank(related, List.of(), library, Set.of());

        assertEquals(1, ranked.size());
        assertEquals("Fix You", ranked.get(0).title());
        assertEquals("Coldplay", ranked.get(0).artist());
    }

    @Test public void ranksSongsSurfacedByMoreSeedsFirstAndMergesDuplicateUploads() {
        Map<String, List<OnlineSong>> related = new LinkedHashMap<>();
        related.put("a", List.of(upload("AAAAAAAAAAA", "Solo - Only Once", "Solo"),
                upload("BBBBBBBBBBB", "Band - Shared Song", "Band")));
        related.put("b", List.of(upload("CCCCCCCCCCC", "Band - Shared Song (Official Audio)", "BandVEVO")));

        List<OnlineSong> ranked = OnlineRecommender.rank(related, List.of(), List.of(), Set.of());

        assertEquals(2, ranked.size());
        assertEquals("Shared Song", ranked.get(0).title());
    }

    @Test public void dropsNonSongsAndExcludedUrls() {
        Map<String, List<OnlineSong>> related = Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Best Of 2020 Mix", "Channel"),
                new OnlineSong("https://www.youtube.com/watch?v=BBBBBBBBBBB", "Live now", "Channel", -1),
                upload("CCCCCCCCCCC", "Artist - Excluded", "Artist"),
                upload("DDDDDDDDDDD", "Artist - Remix Kept", "Artist")));

        List<OnlineSong> ranked = OnlineRecommender.rank(related, List.of(), List.of(),
                Set.of("https://www.youtube.com/watch?v=CCCCCCCCCCC"));

        assertEquals(List.of("Remix Kept"), ranked.stream().map(OnlineSong::title).toList());
    }

    @Test public void seedsRotateAcrossRefreshRounds() {
        List<PlaylistEntry> playlist = new ArrayList<>();
        for (int i = 0; i < 20; i++) playlist.add(new PlaylistEntry("p" + i, "Song " + i, "Artist", -1));

        List<String> first = OnlineRecommender.seeds(playlist, 0);
        List<String> second = OnlineRecommender.seeds(playlist, 1);

        assertEquals(OnlineRecommender.SEEDS_PER_ROUND, first.size());
        assertFalse(first.equals(second));
        assertTrue(first.get(0).startsWith("Artist Song"));
    }
}
