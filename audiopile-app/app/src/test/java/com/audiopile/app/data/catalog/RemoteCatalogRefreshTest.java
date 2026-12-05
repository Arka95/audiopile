package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.ImportIds;
import com.audiopile.app.importing.PlaylistImport;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.RemoteTrack;

import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/** Metadata-only refresh coverage with fake providers and in-memory portable catalog files. */
public class RemoteCatalogRefreshTest {
    private static final String URL = "https://open.spotify.com/playlist/ONE";
    private static final String OTHER = "https://open.spotify.com/playlist/TWO";

    @Test public void completeRefreshPersistsRemovalsOrderAndMetadataWithoutResettingAudioCheckpoints() throws Exception {
        Fixture fixture = new Fixture();
        CatalogSong downloaded = CatalogSong.pending("one", URL, track("one"))
                .beginAttempt("saved-run").completed("video", "../Music/one.mp3").markPublished();
        try (CatalogStore store = fixture.open()) {
            store.putSong(downloaded);
            store.putSong(CatalogSong.pending("removed", URL, track("removed")));
            store.putPlaylist(new CatalogPlaylist(OTHER, "Other", "", true, 1, 0));
            store.putSong(CatalogSong.pending("other", OTHER, track("untouched")));
            RemoteTrack renamed = new RemoteTrack("one", "Updated title", "Artist", "Album", 8, 200, "source");
            var report = fixture.refresh(store, (source, cancellation) -> source.url().equals(URL)
                    ? new RemotePlaylist(source, "Updated playlist", List.of(track("new"), renamed), true, 2)
                    : new RemotePlaylist(source, "Other", List.of(track("untouched")), true, 1));
            assertEquals(new RemoteCatalogRefresh.Report(2, 0, 0), report);
            List<CatalogSong> songs = store.songs(URL);
            assertEquals(List.of("new", "one"), songs.stream().map(song -> song.track().songId()).toList());
            assertEquals(List.of(1, 2), songs.stream().map(song -> song.track().position()).toList());
            assertEquals(CatalogSong.PENDING, songs.get(0).status());
            assertEquals("", songs.get(0).localPath());
            CatalogSong retained = songs.get(1);
            assertEquals("one", retained.key());
            assertEquals(downloaded.localPath(), retained.localPath());
            assertEquals(downloaded.youtubeUrl(), retained.youtubeUrl());
            assertEquals(downloaded.attemptRunId(), retained.attemptRunId());
            assertEquals(downloaded.attempts(), retained.attempts());
            assertEquals(downloaded.published(), retained.published());
            assertEquals("Updated title", retained.track().title());
            assertEquals("content://local/playlist", store.playlist(URL).documentUri());
            assertEquals(1234, store.playlist(URL).lastSyncedAt());
        }
        try (CatalogStore reopened = fixture.open()) {
            assertEquals("Updated playlist", reopened.playlist(URL).name());
            assertEquals(2, reopened.songs(URL).size());
            assertEquals("other", reopened.songs(OTHER).get(0).key());
        }
    }

    @Test public void partialSnapshotRetainsMissingRowsButStillAddsNewSongsAndHonorsBlacklist() throws Exception {
        Fixture fixture = new Fixture();
        fixture.blacklist.add(track("blocked"));
        try (CatalogStore store = fixture.open()) {
            store.putSong(CatalogSong.pending("missing", URL, track("missing")));
            store.putSong(CatalogSong.pending("blocked", URL, track("blocked")));
            var report = fixture.refresh(store, (source, cancellation) ->
                    new RemotePlaylist(source, "Partial", List.of(track("new"), track("blocked")), false, 50));
            assertEquals(new RemoteCatalogRefresh.Report(1, 1, 0), report);
            assertEquals(List.of("new", "missing"),
                    store.songs(URL).stream().map(song -> song.track().songId()).toList());
            assertFalse(store.playlist(URL).countVerified());
        }
    }

    @Test public void verifiedEmptySnapshotClearsMembershipButUnverifiedEmptySnapshotDoesNot() throws Exception {
        Fixture fixture = new Fixture();
        try (CatalogStore store = fixture.open()) {
            store.putSong(CatalogSong.pending("one", URL, track("one")));
            fixture.refresh(store, (source, cancellation) ->
                    new RemotePlaylist(source, "Unknown count", List.of(), false, -1));
            assertEquals(1, store.songs(URL).size());
            fixture.refresh(store, (source, cancellation) ->
                    new RemotePlaylist(source, "Empty", List.of(), true, 0));
            assertTrue(store.songs(URL).isEmpty());
            assertNotNull(store.playlist(URL));
        }
        try (CatalogStore reopened = fixture.open()) { assertTrue(reopened.songs(URL).isEmpty()); }
    }

    @Test public void providerFailureAndWrongSourceNeverEraseMembershipOrBlockOtherProviders() throws Exception {
        Fixture fixture = new Fixture();
        try (CatalogStore store = fixture.open()) {
            store.putSong(CatalogSong.pending("one", URL, track("one")));
            store.putPlaylist(new CatalogPlaylist(OTHER, "Other", "", false, -1, 0));
            var report = fixture.refresh(store, (source, cancellation) -> {
                if (source.url().equals(URL)) throw new IOException("Provider unavailable");
                return new RemotePlaylist(source, "Other updated", List.of(track("two")), true, 1);
            });
            assertEquals(new RemoteCatalogRefresh.Report(1, 0, 1), report);
            assertEquals("one", store.songs(URL).get(0).key());
            assertEquals("Other updated", store.playlist(OTHER).name());
            var wrongSource = fixture.refresh(store, (source, cancellation) ->
                    new RemotePlaylist("https://open.spotify.com/playlist/WRONG", "Wrong", List.of(), true, 0));
            assertEquals(new RemoteCatalogRefresh.Report(0, 0, 2), wrongSource);
            assertEquals(1, store.songs(URL).size());
            assertEquals(1, store.songs(OTHER).size());
        }
    }

    @Test public void exportFailureRestoresPriorMembershipAndMetadataBeforeReturningFailure() throws Exception {
        Fixture fixture = new Fixture();
        try (CatalogStore store = fixture.open()) {
            store.putSong(CatalogSong.pending("one", URL, track("one")));
            CatalogPlaylist before = store.playlist(URL);
            fixture.failNextExport = true;
            assertThrows(IOException.class, () -> fixture.refresh(store, (source, cancellation) ->
                    new RemotePlaylist(source, "Changed", List.of(), true, 0)));
            assertEquals(before, store.playlist(URL));
            assertEquals("one", store.songs(URL).get(0).key());
            assertEquals(2, fixture.exports);
        }
        try (CatalogStore reopened = fixture.open()) { assertEquals(1, reopened.songs(URL).size()); }
    }

    @Test public void cancellationAfterExtractionLeavesTheSavedSnapshotUntouched() throws Exception {
        Fixture fixture = new Fixture();
        AtomicBoolean cancelled = new AtomicBoolean();
        try (CatalogStore store = fixture.open()) {
            store.putSong(CatalogSong.pending("one", URL, track("one")));
            PlaylistImport provider = (source, cancellation) -> {
                cancelled.set(true);
                return new RemotePlaylist(source, "Empty", List.of(), true, 0);
            };
            assertThrows(InterruptedException.class, () ->
                    new RemoteCatalogRefresh(store, provider, fixture.blacklist, () -> {
                        if (cancelled.get()) throw new InterruptedException();
                    }, fixture::export).run());
            assertEquals(1, store.songs(URL).size());
            assertEquals(0, fixture.exports);
        }
    }

    @Test public void repeatedTracksRetainSeparateOccurrencesEvenWhenLegacyKeysHaveGaps() throws Exception {
        Fixture fixture = new Fixture();
        try (CatalogStore store = fixture.open()) {
            String gappedKey = ImportIds.hash(URL + "\n" + track("one").identity()) + ":2";
            store.putSong(CatalogSong.pending(gappedKey, URL, track("one"))
                    .completed("video", "../Music/one.mp3"));
            PlaylistImport provider = (source, cancellation) ->
                    new RemotePlaylist(source, "Repeated", List.of(track("one"), track("one")), true, 2);
            fixture.refresh(store, provider);
            List<CatalogSong> songs = store.songs(URL);
            assertEquals(2, songs.size());
            assertEquals(gappedKey, songs.get(0).key());
            assertNotEquals(songs.get(0).key(), songs.get(1).key());
            assertEquals(CatalogSong.DOWNLOADED, songs.get(0).status());
            fixture.refresh(store, provider);
            assertEquals(songs, store.songs(URL));
        }
    }

    private static RemoteTrack track(String id) {
        return new RemoteTrack(id, id, "Artist", "", 1, 180, "");
    }

    private static final class Fixture {
        final Map<String, String> disk = new HashMap<>();
        final SongBlacklist blacklist = new SongBlacklist("");
        boolean failNextExport;
        int exports;

        Fixture() throws Exception {
            try (CatalogStore store = open()) {
                store.putPlaylist(new CatalogPlaylist(URL, "Original", "content://local/playlist",
                        true, 1, 0).withLastSyncedAt(1234));
            }
        }

        CatalogStore open() throws IOException {
            return new CsvCatalogStore(new CsvCatalogStore.Files() {
                @Override public String read(String name) { return disk.getOrDefault(name, ""); }
                @Override public void write(String name, String text) { disk.put(name, text); }
            });
        }

        RemoteCatalogRefresh.Report refresh(CatalogStore store, PlaylistImport provider) throws Exception {
            return new RemoteCatalogRefresh(store, provider, blacklist,
                    () -> {}, this::export).run();
        }

        void export(CatalogStore store) throws IOException {
            exports++;
            if (failNextExport) {
                failNextExport = false;
                throw new IOException("Export failed");
            }
        }
    }
}
