package com.audiopile.app.ui.home;

import static org.junit.Assert.assertEquals;

import com.audiopile.app.data.model.PlaylistSummary;

import org.junit.Test;

import java.util.List;

/** Checks the order of the playlists screen in both sort directions. */
public final class PlaylistOrderTest {
    @Test public void favouritesStaysFirstInBothDirections() {
        var source = List.of(playlist("Vibes"), playlist("favourites"), playlist("Absolut"));
        assertEquals(List.of("favourites", "Absolut", "Vibes"), names(MainViewModel.sorted(source, true)));
        assertEquals(List.of("favourites", "Vibes", "Absolut"), names(MainViewModel.sorted(source, false)));
    }

    private static PlaylistSummary playlist(String name) {
        return new PlaylistSummary(name, name + ".m3u", "uri-" + name, 0, 0);
    }

    private static List<String> names(List<PlaylistSummary> playlists) {
        return playlists.stream().map(PlaylistSummary::getName).toList();
    }
}
