package com.audiopile.app.jobs;

import androidx.work.Data;
import androidx.work.WorkInfo;

import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.Assert.*;

/** Checks logical retry identity and eligibility using WorkManager value objects only. */
public class ImportJobsTest {
    @Test public void retryReplacesItsOriginalTileWithoutMergingSeparateShares() {
        WorkInfo original = job(UUID.randomUUID(), WorkInfo.State.FAILED, "", 1, 6);
        WorkInfo retry = job(UUID.randomUUID(), WorkInfo.State.RUNNING, original.getId().toString(), 2, 0);
        WorkInfo separateShare = job(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, "", 3, 0);
        List<WorkInfo> visible = ImportJobs.latestAttempts(List.of(retry, separateShare, original));
        assertEquals(2, visible.size());
        assertTrue(visible.contains(retry));
        assertTrue(visible.contains(separateShare));
        assertFalse(visible.contains(original));
        assertEquals(ImportJobs.identity(original), ImportJobs.identity(retry));
        String identity = UUID.randomUUID().toString();
        WorkInfo first = job(UUID.randomUUID(), WorkInfo.State.FAILED, identity, 1, 0);
        WorkInfo second = job(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, identity, 2, 1);
        WorkInfo third = job(UUID.randomUUID(), WorkInfo.State.ENQUEUED, identity, 3, 0);
        assertEquals(List.of(third), ImportJobs.latestAttempts(List.of(second, third, first)));
    }

    @Test public void onlyFullAndPartialFailuresCanBeRetried() {
        assertTrue(ImportJobs.canRetry(job(UUID.randomUUID(), WorkInfo.State.FAILED, "", 1, 0)));
        assertTrue(ImportJobs.canRetry(job(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, "", 1, 2)));
        for (WorkInfo.State state : List.of(WorkInfo.State.SUCCEEDED, WorkInfo.State.CANCELLED,
                WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)) {
            assertFalse(ImportJobs.canRetry(job(UUID.randomUUID(), state, "", 1, 0)));
        }
        assertFalse(ImportJobs.canRetry(job(UUID.randomUUID(), WorkInfo.State.CANCELLED, "", 1, 2)));
    }

    @Test public void removalHidesAllAttemptsWithoutAffectingSeparateSharesAndUndoRestoresTheLatest() {
        String identity = UUID.randomUUID().toString();
        WorkInfo first = job(UUID.randomUUID(), WorkInfo.State.FAILED, identity, 1, 2);
        WorkInfo retry = job(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, identity, 2, 0);
        WorkInfo separate = job(UUID.randomUUID(), WorkInfo.State.CANCELLED, "", 3, 0);
        List<WorkInfo> work = List.of(first, retry, separate);
        assertTrue(ImportJobs.canRemove(work, retry));
        Set<String> persistedRemoval = Set.of(ImportJobs.identity(retry));
        assertEquals(List.of(separate), ImportJobs.visibleAttempts(work, persistedRemoval));
        List<WorkInfo> restored = ImportJobs.visibleAttempts(work, Set.of());
        assertEquals(2, restored.size());
        assertTrue(restored.contains(retry));
        assertFalse(restored.contains(first));
    }

    @Test public void staleFinishedRowsCannotRemoveActiveRetries() {
        String identity = UUID.randomUUID().toString();
        WorkInfo first = job(UUID.randomUUID(), WorkInfo.State.FAILED, identity, 1, 2);
        for (WorkInfo.State state : List.of(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED)) {
            WorkInfo retry = job(UUID.randomUUID(), state, identity, 2, 0);
            List<WorkInfo> work = List.of(first, retry);
            assertFalse(ImportJobs.canRemove(work, first));
            assertEquals(List.of(retry), ImportJobs.visibleAttempts(work, Set.of(identity)));
        }
        assertFalse(ImportJobs.canRemove(List.of(), first));
    }

    @Test public void retriesReuseImportedMetadataOnlyAfterTrackPreparation() {
        WorkInfo beforeImport = job(UUID.randomUUID(), WorkInfo.State.FAILED, "", 1, 0);
        assertFalse(ImportJobs.hasImportedTracks(beforeImport));
        WorkInfo partial = new WorkInfo(UUID.randomUUID(), WorkInfo.State.SUCCEEDED, Set.of(),
                new Data.Builder().putString("name", "Playlist").putInt("total", 3).putInt("failed", 1).build());
        assertTrue(ImportJobs.hasImportedTracks(partial));
    }

    @Test public void sourceFailuresRetryExtractionEvenWhenRecoveryReportedExistingTracks() {
        for (String code : List.of("source_format_changed", "source_incomplete")) {
            WorkInfo failed = new WorkInfo(UUID.randomUUID(), WorkInfo.State.FAILED, Set.of(),
                    new Data.Builder().putString("name", "Existing").putInt("total", 3)
                            .putString("error_code", code).build());
            assertTrue(ImportJobs.canRetry(failed));
            assertFalse(ImportJobs.hasImportedTracks(failed));
        }
    }

    @Test public void aSyncAllJobIsRecognisedRetriableAfterFailedPlaylistsAndMarksEveryLinkActive() {
        WorkInfo running = multiple(WorkInfo.State.RUNNING, new Data.Builder().build());
        WorkInfo finishedWithFailures = multiple(WorkInfo.State.SUCCEEDED,
                new Data.Builder().putInt("playlists_failed", 2).build());
        WorkInfo finishedClean = multiple(WorkInfo.State.SUCCEEDED, new Data.Builder().build());
        WorkInfo single = job(UUID.randomUUID(), WorkInfo.State.ENQUEUED, "", 1, 0);

        assertTrue(ImportJobs.isMultiple(running));
        assertFalse(ImportJobs.isMultiple(single));
        assertTrue(ImportJobs.canRetry(finishedWithFailures));
        assertFalse(ImportJobs.canRetry(finishedClean));
        assertEquals(Set.of(ImportJobs.ALL_SOURCES, "https://music.amazon.in/playlists/SAME"),
                ImportJobs.activeSources(List.of(running, single, finishedWithFailures)));
        assertEquals(Set.of(), ImportJobs.activeSources(List.of(finishedClean, finishedWithFailures)));
    }

    @Test public void anAudioJobIsRecognisedAndKeepsItsLinkForRetry() {
        String link = "https://music.amazon.in/tracks/B0FSRPD7RN";
        WorkInfo audio = new WorkInfo(UUID.randomUUID(), WorkInfo.State.FAILED,
                Set.of(ImportJobs.TAG, ImportJobs.AUDIO_TAG, "playlist:" + link, "created:1"), new Data.Builder().build());
        assertTrue(ImportJobs.isAudio(audio));
        assertTrue(ImportJobs.canRetry(audio));
        assertEquals(link, ImportJobs.source(audio));
        assertFalse(ImportJobs.isAudio(job(UUID.randomUUID(), WorkInfo.State.FAILED, "", 1, 0)));
    }

    @Test public void aRemoteRefreshIsRetriableOnlyWhenItOrAPlaylistFailed() {
        assertTrue(ImportJobs.canRetry(refresh(WorkInfo.State.FAILED, 0)));
        assertTrue(ImportJobs.canRetry(refresh(WorkInfo.State.SUCCEEDED, 1)));
        assertFalse(ImportJobs.canRetry(refresh(WorkInfo.State.SUCCEEDED, 0)));
        assertEquals("", ImportJobs.songUrl(refresh(WorkInfo.State.RUNNING, 0)));
    }

    private static WorkInfo refresh(WorkInfo.State state, int failed) {
        return new WorkInfo(UUID.randomUUID(), state,
                Set.of(PlaylistRefreshJobs.TAG, PlaylistRefreshJobs.REMOTE_TAG, "job:" + UUID.randomUUID(), "created:1"),
                new Data.Builder().putInt("failed", failed).build());
    }

    private static WorkInfo multiple(WorkInfo.State state, Data output) {
        return new WorkInfo(UUID.randomUUID(), state,
                Set.of(ImportJobs.TAG, ImportJobs.MULTIPLE_TAG, "job:" + UUID.randomUUID(), "created:1"), output);
    }

    private static WorkInfo job(UUID id, WorkInfo.State state, String identity, long created, int failures) {
        java.util.Set<String> tags = new java.util.HashSet<>(Set.of(
                ImportJobs.TAG, "playlist:https://music.amazon.in/playlists/SAME", "created:" + created));
        if (!identity.isEmpty()) tags.add("job:" + identity);
        return new WorkInfo(id, state, tags, new Data.Builder().putInt("failed", failures).build());
    }
}
