package com.audiopile.app.jobs;

import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;

/** The Sync of all playlists leaves a link to its own single-playlist job and keeps the stored order. */
public class MultiSyncPlanTest {
    @Test public void linksWithAnUnfinishedSingleJobAreLeftToThatJob() {
        List<String> links = MultiSyncPlan.linksToSync(List.of("a", "b", "c"), Set.of("b"));

        assertEquals(List.of("a", "c"), links);
    }

    @Test public void theSyncAllMarkerAndDuplicateLinksDoNotChangeTheResult() {
        List<String> links = MultiSyncPlan.linksToSync(List.of("a", "b", "a"), Set.of(ImportJobs.ALL_SOURCES));

        assertEquals(List.of("a", "b"), links);
    }

    @Test public void noStoredLinksGiveNothingToSync() {
        assertEquals(List.of(), MultiSyncPlan.linksToSync(List.of(), Set.of("a")));
    }
}
