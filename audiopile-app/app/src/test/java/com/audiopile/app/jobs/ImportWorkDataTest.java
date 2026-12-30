package com.audiopile.app.jobs;

import androidx.work.Data;

import com.audiopile.core.MultiPlaylistImportJob;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.importing.MultiPlaylistWorkflow;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.stats.JobStatus;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.*;

/** The WorkManager keys and values the Downloads screen depends on stay stable. */
public class ImportWorkDataTest {
    @Test public void stageDataCarriesEveryCounterOfTheLatestProgress() {
        ImportProgress progress = new ImportProgress("downloading", "Mix", 10, 4, 2, 1, 1, "Song", 2, 55);

        Data data = ImportWorkData.stage("downloading", 3, progress).build();

        assertEquals("downloading", data.getString("stage"));
        assertEquals(3, data.getInt("parallel_limit", 0));
        assertEquals("Mix", data.getString("name"));
        assertEquals("Song", data.getString("title"));
        assertEquals(10, data.getInt("total", -1));
        assertEquals(4, data.getInt("completed", -1));
        assertEquals(2, data.getInt("downloaded", -1));
        assertEquals(1, data.getInt("reused", -1));
        assertEquals(1, data.getInt("failed", -1));
        assertEquals(2, data.getInt("attempt", -1));
        assertEquals(55, data.getInt("percent", -1));
    }

    @Test public void stageDataBeforeAnyProgressHasOnlyStageAndParallelLimit() {
        Data data = ImportWorkData.stage("reading_playlist", 1, null).build();

        assertEquals("reading_playlist", data.getString("stage"));
        assertNull(data.getString("name"));
        assertEquals(-1, data.getInt("total", -1));
    }

    @Test public void longNamesAndTitlesAreCutToTheStoredLimit() {
        String longText = "x".repeat(ImportWorkData.MAX_TEXT + 40);

        Data data = ImportWorkData.stage("downloading", 1,
                new ImportProgress("downloading", longText, 1, 0, 0, 0, 0, longText, 1, 0)).build();

        assertEquals(ImportWorkData.MAX_TEXT, data.getString("name").length());
        assertEquals(ImportWorkData.MAX_TEXT, data.getString("title").length());
    }

    @Test public void reportSelectsPartialStageAndAddsVerificationFields() {
        ImportWorkflow.Report partial = new ImportWorkflow.Report("Mix", 5, 3, 1, 1, false, 8, 1234, null);
        ImportWorkflow.Report clean = new ImportWorkflow.Report("Mix", 5, 4, 1, 0, true, 5, 99, null);

        assertEquals("partial", ImportWorkData.outcome(partial));
        assertEquals("completed", ImportWorkData.outcome(clean));
        Data data = ImportWorkData.withReport(ImportWorkData.stage("partial", 1, null), partial).build();
        assertFalse(data.getBoolean("count_verified", true));
        assertEquals(8, data.getInt("expected_count", -1));
        assertEquals(1234L, data.getLong("wall_ms", -1));
        assertEquals(Optional.empty(), ImportErrorCodes.parse(data.getString("error_code")));
    }

    @Test public void syncProgressNamesTheReadPlaylistAndKeepsTheRunWideCounts() {
        ImportProgress reading = new ImportProgress("reading_playlist", "", 40, 3, 2, 1, 0, "https://a", 0, 0, 4, 5);
        ImportProgress downloading = new ImportProgress("downloading", "", 40, 3, 2, 1, 0, "Song", 1, 20, 4, 5);

        ImportProgress named = ImportWorkData.syncProgress(reading, "Mix");
        Data data = ImportWorkData.syncStage("reading_playlist", 2, named, 5).build();

        assertEquals("Mix", data.getString("name"));
        assertEquals("", data.getString("title"));
        assertEquals(40, data.getInt("total", -1));
        assertEquals(3, data.getInt("completed", -1));
        assertEquals(4, data.getInt("playlists_done", -1));
        assertEquals(5, data.getInt("playlists", -1));
        assertSame(downloading, ImportWorkData.syncProgress(downloading, "Mix"));
    }

    @Test public void syncReportCarriesAggregateCountsAndFailedPlaylists() {
        MultiPlaylistWorkflow.PlaylistOutcome ok = new MultiPlaylistWorkflow.PlaylistOutcome(
                "https://a", "A", "", 5, 3, false, 3);
        MultiPlaylistWorkflow.PlaylistOutcome broken = new MultiPlaylistWorkflow.PlaylistOutcome(
                "https://b", "", "source_incomplete", 5, 0, false, 0);
        MultiPlaylistImportJob.Report partial = new MultiPlaylistImportJob.Report("job", JobStatus.PARTIAL,
                List.of(ok, broken), 3, 4, 2, 1, 1, 900, 10, 700);
        MultiPlaylistImportJob.Report clean = new MultiPlaylistImportJob.Report("job", JobStatus.COMPLETED,
                List.of(ok), 3, 3, 3, 0, 0, 100, 10, 80);

        assertEquals("partial", ImportWorkData.syncOutcome(partial));
        assertEquals("completed", ImportWorkData.syncOutcome(clean));
        Data data = ImportWorkData.withSyncReport(ImportWorkData.syncStage("partial", 3, null, 2), partial).build();
        assertEquals(4, data.getInt("total", -1));
        assertEquals(4, data.getInt("completed", -1));
        assertEquals(2, data.getInt("downloaded", -1));
        assertEquals(1, data.getInt("reused", -1));
        assertEquals(1, data.getInt("failed", -1));
        assertEquals(2, data.getInt("playlists", -1));
        assertEquals(1, data.getInt("playlists_failed", -1));
        assertTrue(data.getBoolean("count_verified", false));
        assertEquals(900L, data.getLong("wall_ms", -1));
        assertEquals(2, data.getInt("playlists_done", -1));
    }

    @Test public void syncReportListsFailedPlaylistsWithTheirNameAndCode() {
        MultiPlaylistWorkflow.PlaylistOutcome ok = new MultiPlaylistWorkflow.PlaylistOutcome(
                "https://a", "A", "", 5, 3, false, 3);
        MultiPlaylistWorkflow.PlaylistOutcome unread = new MultiPlaylistWorkflow.PlaylistOutcome(
                "https://b", "", "source_incomplete", 5, 0, false, 0);
        MultiPlaylistWorkflow.PlaylistOutcome unpublished = new MultiPlaylistWorkflow.PlaylistOutcome(
                "https://c", "C", "storage", 5, 2, false, 0);
        MultiPlaylistImportJob.Report report = new MultiPlaylistImportJob.Report("job", JobStatus.PARTIAL,
                List.of(ok, unread, unpublished), 3, 4, 2, 1, 0, 900, 10, 700);

        Data data = ImportWorkData.withSyncReport(ImportWorkData.syncStage("partial", 3, null, 3), report,
                Map.of("https://b", "Bee")).build();

        assertEquals("Bee · source_incomplete\nC · storage", data.getString("failed_playlists"));
    }
}
