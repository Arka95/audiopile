package com.audiopile.app.recommendations;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistEntry;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class OnlineRecommenderTest {
    private static OnlineTrack upload(String id, String name, String channel) {
        return new OnlineTrack("https://www.youtube.com/watch?v=" + id, name, channel, 200);
    }

    private static LibraryTrack track(String path, String title, String artist) {
        return new LibraryTrack(path, artist + " - " + title, path, title, artist, 1, 1);
    }

    @Test public void searchResultsLoseUploadDecorationButAreNeverRejected() {
        OnlineTrack official = OnlineRecommender.asSong(
                upload("AAAAAAAAAAA", "Coldplay - Yellow (Official Video)", "ColdplayVEVO"));
        assertEquals("Yellow", official.title());
        assertEquals("Coldplay", official.artist());
        OnlineTrack lyrics = OnlineRecommender.asSong(upload("BBBBBBBBBBB", "Coldplay - Yellow", "Lyrics Channel"));
        assertEquals("Coldplay - Yellow", lyrics.title());
        assertEquals("Lyrics Channel", lyrics.artist());
    }

    @Test public void excludesLibraryTracksByVideoIdAndByTitleArtist() {
        Map<String, List<OnlineTrack>> related = Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Owned By Id", "Someone"),
                upload("BBBBBBBBBBB", "Coldplay - Yellow (Official Video)", "Coldplay"),
                upload("CCCCCCCCCCC", "Fix You", "Coldplay - Topic")));
        List<LibraryTrack> library = List.of(
                track("../Music/x [AAAAAAAAAAA] [sig].m4a", "Whatever", "Other"),
                track("../Music/yellow.mp3", "Yellow", "Coldplay"));

        List<OnlineTrack> ranked = OnlineRecommender.rank(related, List.of(), library, Set.of());

        assertEquals(1, ranked.size());
        assertEquals("Fix You", ranked.get(0).title());
        assertEquals("Coldplay", ranked.get(0).artist());
    }

    @Test public void ranksTracksSurfacedByMoreSeedsFirstAndMergesDuplicateUploads() {
        Map<String, List<OnlineTrack>> related = new LinkedHashMap<>();
        related.put("a", List.of(upload("AAAAAAAAAAA", "Solo - Only Once", "Solo"),
                upload("BBBBBBBBBBB", "Band - Shared Song", "Band")));
        related.put("b", List.of(upload("CCCCCCCCCCC", "Band - Shared Song (Official Audio)", "BandVEVO")));

        List<OnlineTrack> ranked = OnlineRecommender.rank(related, List.of(), List.of(), Set.of());

        assertEquals(2, ranked.size());
        assertEquals("Shared Song", ranked.get(0).title());
    }

    @Test public void dropsNonTracksAndExcludedUrls() {
        Map<String, List<OnlineTrack>> related = Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Best Of 2020 Mix", "Channel"),
                new OnlineTrack("https://www.youtube.com/watch?v=BBBBBBBBBBB", "Live now", "Channel", -1),
                upload("CCCCCCCCCCC", "Artist - Excluded", "Artist"),
                upload("DDDDDDDDDDD", "Artist - Remix Kept", "Artist")));

        List<OnlineTrack> ranked = OnlineRecommender.rank(related, List.of(), List.of(),
                Set.of("https://www.youtube.com/watch?v=CCCCCCCCCCC"));

        assertEquals(List.of("Remix Kept"), ranked.stream().map(OnlineTrack::title).toList());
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

    @Test public void exhaustedRoundsEventuallyCoverEverySeedEvenForMultiplesOfSix() {
        List<PlaylistEntry> playlist = new ArrayList<>();
        for (int i = 0; i < 18; i++) playlist.add(new PlaylistEntry("p" + i, "Song " + i, "Artist", -1));
        Set<String> visited = new java.util.HashSet<>();
        for (int round = 0; round < 3; round++) visited.addAll(OnlineRecommender.seeds(playlist, round));
        assertEquals(18, visited.size());
    }

    @Test public void duplicateUploadsCannotInflateOneSeedsPositionSignal() {
        var single = upload("AAAAAAAAAAA", "Artist - Single", "Artist");
        var repeated = upload("BBBBBBBBBBB", "Artist - Repeated", "Artist");
        var duplicate = upload("CCCCCCCCCCC", "Artist - Repeated (Official Audio)", "Artist");
        List<OnlineTrack> ranked = OnlineRecommender.rank(Map.of("seed",
                List.of(single, repeated, duplicate, duplicate, duplicate)), List.of(), List.of(), Set.of());
        assertEquals(List.of("Single", "Repeated"), ranked.stream().map(OnlineTrack::title).toList());
    }

    @Test public void pendingTrackExcludesAlternateUploadsAndSameUrlMetadataVariantsMerge() {
        var first = upload("AAAAAAAAAAA", "Artist - Pending", "Artist");
        var duplicate = upload("BBBBBBBBBBB", "Artist - Pending (Official Video)", "Artist");
        var remaining = upload("CCCCCCCCCCC", "Artist - Another Official Music Video", "Artist");
        var variant = upload("CCCCCCCCCCC", "Different metadata", "Other Channel");
        var ranked = OnlineRecommender.rank(Map.of("seed", List.of(first, duplicate, remaining, variant)),
                List.of(), List.of(), Set.of(first.url()));
        assertEquals(1, ranked.size());
        assertEquals("Another", ranked.get(0).title());
    }

    @Test public void excludesCurrentPlaylistEvenWhenTheLibraryIndexIsEmpty() {
        var playlist = List.of(new PlaylistEntry("../Music/owned.mp3", "Owned", "Artist", 200));
        var ranked = OnlineRecommender.rank(Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Artist - Owned (Official Audio)", "Artist"))),
                playlist, List.of(), Set.of());
        assertTrue(ranked.isEmpty());
    }

    @Test public void cleansActualMixedCasePromotionalSuffixesWithoutRemovingTrackNames() {
        var ranked = OnlineRecommender.rank(Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Jaded (Official Music Video)", "Artist"),
                upload("BBBBBBBBBBB", "Into The Fire (Official Music Video)", "Artist"),
                upload("CCCCCCCCCCC", "where did you go? (OFFICIAL VISUALIZER)", "Artist"),
                upload("DDDDDDDDDDD", "Better Days (Official Music Video)", "Artist"))),
                List.of(), List.of(), Set.of());
        assertEquals(Set.of("Jaded", "Into The Fire", "where did you go?", "Better Days"),
                new java.util.HashSet<>(ranked.stream().map(OnlineTrack::title).toList()));
    }

    @Test public void dropsReportedSpokenClickbaitButKeepsMusicWithFunnyInItsTitle() {
        var ranked = OnlineRecommender.rank(Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Nobody Expected Benedict Cumberbatch to Be This Funny", "Brain Hits"),
                upload("BBBBBBBBBBB", "Funny Little World (Official Audio)", "Artist"))),
                List.of(), List.of(), Set.of());
        assertEquals(List.of("Funny Little World"), ranked.stream().map(OnlineTrack::title).toList());
    }

    @Test public void previewOwnershipLookupUsesPermanentTrackIdentity() {
        var track = upload("AAAAAAAAAAA", "Song", "Artist");
        var permanent = track("../Music/Song [AAAAAAAAAAA].m4a", "Different title", "Artist");
        assertEquals(permanent, OnlineRecommender.findOwned(track, List.of(permanent)));
        assertEquals(null, OnlineRecommender.findOwned(track, List.of()));
    }

    @Test public void rejectsSportsHighlightsWithoutRejectingMusicTitledHighlights() {
        var ranked = OnlineRecommender.rank(Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Race Highlights | 2026 Abu Dhabi Grand Prix", "FORMULA 1"),
                upload("BBBBBBBBBBB", "Match Highlights | Home vs Away", "Sports"),
                upload("CCCCCCCCCCC", "Highlights (Official Audio)", "Artist"))),
                List.of(), List.of(), Set.of());
        assertEquals(List.of("Highlights"), ranked.stream().map(OnlineTrack::title).toList());
    }

    @Test public void rejectsNarrativeChannelsAndEverydayVideoTitlesWithoutAnArtistBlacklist() {
        var ranked = OnlineRecommender.rank(Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Sorry everyone, I cannot do this anymore", "Weekend Vlogs"),
                upload("BBBBBBBBBBB", "Our daily routine", "Family Channel"),
                upload("CCCCCCCCCCC", "My new music studio unboxing", "Creator"),
                upload("DDDDDDDDDDD", "A Song About Tomorrow", "Independent Artist"))),
                List.of(), List.of(), Set.of());
        assertEquals(List.of("A Song About Tomorrow"), ranked.stream().map(OnlineTrack::title).toList());
    }

    @Test public void preservesMusicCoversRemixesAndLivePerformancesEvenOnNarrativeNamedChannels() {
        var ranked = OnlineRecommender.rank(Map.of("seed", List.of(
                upload("AAAAAAAAAAA", "Tomorrow (Acoustic Cover)", "Weekend Vlogs"),
                upload("BBBBBBBBBBB", "Tomorrow (Remix)", "Weekend Vlogs"),
                upload("CCCCCCCCCCC", "Tomorrow (Live at the Theatre)", "Weekend Vlogs"),
                upload("DDDDDDDDDDD", "Tomorrow (Official Music Video)", "Weekend Vlogs"))),
                List.of(), List.of(), Set.of());
        assertEquals(4, ranked.size());
        var batches = new RecommendationBatches();
        batches.update(ranked);
        assertEquals(ranked, batches.visible());
    }
}
