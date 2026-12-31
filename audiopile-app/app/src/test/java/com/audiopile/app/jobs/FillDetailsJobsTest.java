package com.audiopile.app.jobs;

import static org.junit.Assert.assertEquals;

import androidx.work.Data;
import androidx.work.WorkInfo;
import com.audiopile.core.enrichment.EnrichmentReport;
import com.audiopile.core.enrichment.EnrichmentReport.Outcome;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

/** Checks that a playlist filled in batches ends in one result with the counts of all of them. */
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

    /** A finished batch that queued the given next one. */
    private static WorkInfo finished(UUID id, UUID next) {
        return new WorkInfo(id, WorkInfo.State.SUCCEEDED, Set.of(FillDetailsJobs.TAG),
                new Data.Builder().putString("next", next.toString()).build());
    }
}
