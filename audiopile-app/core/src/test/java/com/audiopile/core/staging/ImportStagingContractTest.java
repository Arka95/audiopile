package com.audiopile.core.staging;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.interfaces.IImportStaging;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * The behaviour every {@link IImportStaging} must have, run against each implementation: the in-memory one in
 * this module and the SQL-backed one in {@code core-cli}, which can open a real SQLite database.
 */
public abstract class ImportStagingContractTest {
    private IImportStaging staging;

    /** Creates a fresh, empty staging for one test; the test closes it. */
    protected abstract IImportStaging create() throws Exception;

    @Before public void openStaging() throws Exception {
        staging = create();
    }

    @After public void closeStaging() {
        staging.close();
    }

    @Test public void playlistsAreListedInOrdinalOrderWithTheirFailures() throws Exception {
        staging.begin("job", 1);
        staging.putFailure("job", 1, "https://p/broken", 7, "network_error");
        staging.putPlaylist("job", 0, playlist("https://p/ok", "Ok", track("a"), track("b")), 30);

        List<IImportStaging.PlaylistRow> rows = staging.playlists("job");

        assertEquals(List.of(
                new IImportStaging.PlaylistRow(0, "https://p/ok", "Ok", "", 30, 2),
                new IImportStaging.PlaylistRow(1, "https://p/broken", "", "network_error", 7, 0)), rows);
        assertTrue(rows.get(1).failed());
        assertNull(staging.playlist("job", 1));
    }

    @Test public void aStagedPlaylistKeepsItsTracksInProviderOrder() throws Exception {
        ProviderPlaylist original = new ProviderPlaylist("https://p/one", "One",
                List.of(track("z"), track("a"), track("m")), true, 3, "https://img/playlist.jpg");
        staging.begin("job", 1);
        staging.putPlaylist("job", 0, original, 5);

        assertEquals(original, staging.playlist("job", 0));
    }

    @Test public void stagingAnOrdinalAgainReplacesItsPlaylistAndTracks() throws Exception {
        staging.begin("job", 1);
        staging.putPlaylist("job", 0, playlist("https://p/one", "One", track("a"), track("b")), 5);
        staging.putPlaylist("job", 0, playlist("https://p/one", "One", track("c")), 6);

        assertEquals(List.of("id:c"), identities("job"));
        assertEquals(1, staging.playlists("job").get(0).trackCount());
    }

    @Test public void identitiesArePagedDistinctWithEveryPlaylistTheyOccurIn() throws Exception {
        staging.begin("job", 1);
        staging.putPlaylist("job", 0, playlist("https://p/one", "One", track("a"), track("b"), track("a")), 1);
        staging.putPlaylist("job", 1, playlist("https://p/two", "Two", track("b"), track("c")), 1);

        List<IImportStaging.StagedIdentity> first = staging.identities("job", "", 2);
        List<IImportStaging.StagedIdentity> second = staging.identities("job", first.get(1).identity(), 2);

        assertEquals(List.of(
                new IImportStaging.StagedIdentity("id:a", List.of("https://p/one")),
                new IImportStaging.StagedIdentity("id:b", List.of("https://p/one", "https://p/two"))), first);
        assertEquals(List.of(new IImportStaging.StagedIdentity("id:c", List.of("https://p/two"))), second);
        assertTrue(staging.identities("job", "id:c", 2).isEmpty());
    }

    @Test public void jobsAreIsolatedAndDeletingAJobTwiceIsHarmless() throws Exception {
        staging.begin("one", 1);
        staging.begin("two", 1);
        staging.putPlaylist("one", 0, playlist("https://p/one", "One", track("a")), 1);
        staging.putPlaylist("two", 0, playlist("https://p/two", "Two", track("b")), 1);

        staging.deleteJob("one");
        staging.deleteJob("one");

        assertTrue(staging.playlists("one").isEmpty());
        assertTrue(identities("one").isEmpty());
        assertEquals(List.of("id:b"), identities("two"));
    }

    @Test public void staleJobsAreDeletedByTheirStartTime() throws Exception {
        staging.begin("old", 100);
        staging.begin("new", 900);
        staging.putPlaylist("old", 0, playlist("https://p/old", "Old", track("a")), 1);
        staging.putPlaylist("new", 0, playlist("https://p/new", "New", track("b")), 1);

        assertEquals(List.of("old"), staging.deleteJobsStartedBefore(500));

        assertTrue(staging.playlists("old").isEmpty());
        assertEquals(1, staging.playlists("new").size());
        assertTrue(staging.deleteJobsStartedBefore(500).isEmpty());
    }

    @Test public void rowsCannotBeAddedToAJobThatWasNeverBegun() {
        assertThrows(IOException.class,
                () -> staging.putPlaylist("unknown", 0, playlist("https://p/one", "One", track("a")), 1));
    }

    private List<String> identities(String jobId) throws IOException {
        return staging.identities(jobId, "", 100).stream().map(IImportStaging.StagedIdentity::identity).toList();
    }

    private static ProviderPlaylist playlist(String url, String name, ProviderTrack... tracks) {
        return new ProviderPlaylist(url, name, List.of(tracks), true, tracks.length);
    }

    private static ProviderTrack track(String id) {
        return new ProviderTrack(id, "Song " + id, "Artist", "Album", 1, 120, "https://t/" + id)
                .withDetails("Album", "Various Artists", "Rock");
    }
}
