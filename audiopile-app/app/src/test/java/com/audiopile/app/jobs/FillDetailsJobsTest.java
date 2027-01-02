package com.audiopile.app.jobs;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.work.Data;
import androidx.work.WorkInfo;
import com.audiopile.core.enrichment.EnrichmentReport;
import com.audiopile.core.enrichment.EnrichmentReport.Outcome;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

/** Checks that a playlist filled in batches is one row in Downloads and ends in one result with all counts. */
public class FillDetailsJobsTest {
    @Test public void aPlaylistIsFollowedToItsLastBatchInAnyOrder() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        WorkInfo start = finished(first, second);
        WorkInfo middle = finished(second, third);

        assertEquals(third, FillDetailsJobs.latest(first, List.of(middle, start)));
        assertEquals(second, FillDetailsJobs.latest(first, List.of(start)));
        assertEquals(first, FillDetailsJobs.latest(first, List.of()));
    }

    @Test public void countsOfEarlierBatchesAreAdded() {
        int[] counts = new int[Outcome.values().length];
        counts[Outcome.FILLED.ordinal()] = 3;
        counts[Outcome.NOT_FOUND.ordinal()] = 1;
        Data input = new Data.Builder().putIntArray("counts", counts).build();

        EnrichmentReport report = new EnrichmentReport(Map.of(Outcome.FILLED, 2), null)
                .plus(FillDetailsJobs.earlierCounts(input));

        assertEquals(Map.of(Outcome.FILLED, 5, Outcome.NOT_FOUND, 1), report.counts());
        assertEquals(Map.of(), FillDetailsJobs.earlierCounts(Data.EMPTY));
    }

    @Test public void batchesShareOneRowThatShowsTheWaitingPositionAndThenTheProgress() {
        WorkInfo first = batch(WorkInfo.State.SUCCEEDED, "1", Set.of(), Data.EMPTY, Data.EMPTY);
        WorkInfo waiting = batch(WorkInfo.State.ENQUEUED, "2", Set.of("fill-done:20", "fill-total:45"),
                Data.EMPTY, Data.EMPTY);
        WorkInfo running = batch(WorkInfo.State.RUNNING, "2", Set.of("fill-done:20", "fill-total:45"), Data.EMPTY,
                new Data.Builder().putInt("done", 27).putInt("total", 45).build());

        assertEquals(List.of(waiting), ImportJobs.latestAttempts(List.of(waiting, first)));
        assertEquals("Gym: legs", FillDetailsJobs.name(waiting));
        assertEquals(20, FillDetailsJobs.done(waiting));
        assertEquals(45, FillDetailsJobs.total(waiting));
        assertEquals(27, FillDetailsJobs.done(running));
        assertEquals(0, FillDetailsJobs.total(first));
    }

    @Test public void onlyAPlaylistThatStoppedEarlyCanBeRetried() {
        Data stopped = new Data.Builder().putBoolean("stopped", true).build();
        assertTrue(ImportJobs.canRetry(batch(WorkInfo.State.SUCCEEDED, "1", Set.of(), stopped, Data.EMPTY)));
        assertFalse(ImportJobs.canRetry(batch(WorkInfo.State.SUCCEEDED, "1", Set.of(), Data.EMPTY, Data.EMPTY)));
        assertFalse(ImportJobs.canRetry(batch(WorkInfo.State.CANCELLED, "1", Set.of(), Data.EMPTY, Data.EMPTY)));
    }

    /** A batch of one playlist with the tags every batch carries plus the given ones. */
    private static WorkInfo batch(WorkInfo.State state, String created, Set<String> more, Data output, Data progress) {
        Set<String> tags = new java.util.HashSet<>(Set.of(FillDetailsJobs.TAG, FillDetailsJobs.PLAYLIST_TAG,
                "fill-name:Gym: legs", "fill-uri:content://gym", "job:same", "created:" + created));
        tags.addAll(more);
        return new WorkInfo(UUID.randomUUID(), state, tags, output, progress);
    }

    /** A finished batch that queued the given next one. */
    private static WorkInfo finished(UUID id, UUID next) {
        return new WorkInfo(id, WorkInfo.State.SUCCEEDED, Set.of(FillDetailsJobs.TAG),
                new Data.Builder().putString("next", next.toString()).build());
    }
}
