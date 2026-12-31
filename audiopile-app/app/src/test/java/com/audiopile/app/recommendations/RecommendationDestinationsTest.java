package com.audiopile.app.recommendations;

import static org.junit.Assert.*;

import com.audiopile.app.data.model.PlaylistSummary;
import org.junit.Test;
import java.util.ArrayList;
import java.util.List;

/** Covers read-only picker preparation and exact destination selection without Android or WorkManager. */
public class RecommendationDestinationsTest {
    private static final OnlineTrack TRACK = new OnlineTrack("url", "Song", "Artist", 200);

    private static PlaylistSummary playlist(String name, String uri) {
        return new PlaylistSummary(name, name + ".m3u", uri, 0, 0);
    }

    @Test public void excludesSourceAndCapturesOnlyOfferedOtherDocumentWithoutMutatingChoices() {
        var choices = new ArrayList<>(List.of(playlist("Source", "source"), playlist("Other", "chosen")));
        var selection = new RecommendationDestinations(TRACK, "root", "Source", "source", choices);
        choices.clear();
        assertEquals(1, selection.playlists().size());
        var target = selection.select("root", "source", "chosen");
        assertEquals("chosen", target.getDocumentUri());
        assertEquals("Other", target.getName());
        assertEquals("source", selection.sourceUri());
    }

    @Test public void refusesChangedRootSourceOrUnofferedDestinationInsteadOfFallingBackByName() {
        var selection = new RecommendationDestinations(TRACK, "root", "Source", "source",
                List.of(playlist("Other", "chosen")));
        assertThrows(IllegalArgumentException.class, () -> selection.select("new-root", "source", "chosen"));
        assertThrows(IllegalArgumentException.class, () -> selection.select("root", "rewritten", "chosen"));
        assertThrows(IllegalArgumentException.class, () -> selection.select("root", "source", "same-name-new-uri"));
        assertThrows(IllegalArgumentException.class, () -> selection.select("root", "source", "source"));
    }

    @Test public void noOtherDestinationLeavesAReadOnlyEmptySelection() {
        var selection = new RecommendationDestinations(TRACK, "root", "Source", "source",
                List.of(playlist("Source", "source")));
        assertTrue(selection.playlists().isEmpty());
    }
}
