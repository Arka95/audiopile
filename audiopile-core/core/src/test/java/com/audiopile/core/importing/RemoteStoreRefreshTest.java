package com.audiopile.core.importing;

import com.audiopile.core.model.StableIds;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import com.audiopile.core.store.TrackBlacklist;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.Test;

import static org.junit.Assert.*;
/** Metadata-only refresh coverage with fake providers and in-memory portable store files. */
public class RemoteStoreRefreshTest {
    private static final String URL = "https://open.spotify.com/playlist/ONE";
    private static final String OTHER = "https://open.spotify.com/playlist/TWO";

    @Test public void completeRefreshPersistsRemovalsOrderAndMetadataWithoutResettingAudioCheckpoints() throws Exception {
        Fixture fixture = new Fixture();
        StoredTrack downloaded = StoredTrack.pending("one", URL, track("one"))
                .beginAttempt("saved-run").completed("video", "../Music/one.mp3").markPublished();
        try (IPlaylistStore store = fixture.open()) {
            store.putTrack(downloaded);
            store.putTrack(StoredTrack.pending("removed", URL, track("removed")));
            store.putPlaylist(new StoredPlaylist(OTHER, "Other", true, 1, 0));
            store.putTrack(StoredTrack.pending("other", OTHER, track("untouched")));
            ProviderTrack renamed = new ProviderTrack("one", "Updated title", "Artist", "Album", 8, 200, "source");
            var report = fixture.refresh(store, (source, cancellation) -> source.url().equals(URL)
                    ? new ProviderPlaylist(source, "Updated playlist", List.of(track("new"), renamed), true, 2)
                    : new ProviderPlaylist(source, "Other", List.of(track("untouched")), true, 1));
            assertEquals(new RemoteStoreRefresh.Report(2, 0, 0), report);
            List<StoredTrack> tracks = store.tracks(URL);
            assertEquals(List.of("new", "one"), tracks.stream().map(track -> track.track().trackId()).toList());
            assertEquals(List.of(1, 2), tracks.stream().map(track -> track.track().position()).toList());
            assertEquals(StoredTrack.PENDING, tracks.get(0).status());
            assertEquals("", tracks.get(0).localPath());
            StoredTrack retained = tracks.get(1);
            assertEquals("one", retained.key());
            assertEquals(downloaded.localPath(), retained.localPath());
            assertEquals(downloaded.youtubeUrl(), retained.youtubeUrl());
            assertEquals(downloaded.attemptRunId(), retained.attemptRunId());
            assertEquals(downloaded.attempts(), retained.attempts());
            assertEquals(downloaded.published(), retained.published());
            assertEquals("Updated title", retained.track().title());
            assertEquals("Original", store.playlist(URL).localPlaylist());
            assertEquals(1234, store.playlist(URL).lastSyncedAt());
        }
        try (IPlaylistStore reopened = fixture.open()) {
            assertEquals("Updated playlist", reopened.playlist(URL).name());
            assertEquals(2, reopened.tracks(URL).size());
            assertEquals("other", reopened.tracks(OTHER).get(0).key());
        }
    }

    @Test public void partialSnapshotRetainsMissingRowsButStillAddsNewTracksAndHonorsBlacklist() throws Exception {
        Fixture fixture = new Fixture();
        fixture.blacklist.add(track("blocked"));
        try (IPlaylistStore store = fixture.open()) {
            store.putTrack(StoredTrack.pending("missing", URL, track("missing")));
            store.putTrack(StoredTrack.pending("blocked", URL, track("blocked")));
            var report = fixture.refresh(store, (source, cancellation) ->
                    new ProviderPlaylist(source, "Partial", List.of(track("new"), track("blocked")), false, 50));
            assertEquals(new RemoteStoreRefresh.Report(1, 1, 0), report);
            assertEquals(List.of("new", "missing"),
                    store.tracks(URL).stream().map(track -> track.track().trackId()).toList());
            assertFalse(store.playlist(URL).countVerified());
        }
    }

    @Test public void verifiedEmptySnapshotClearsMembershipButUnverifiedEmptySnapshotDoesNot() throws Exception {
        Fixture fixture = new Fixture();
        try (IPlaylistStore store = fixture.open()) {
            store.putTrack(StoredTrack.pending("one", URL, track("one")));
            fixture.refresh(store, (source, cancellation) ->
                    new ProviderPlaylist(source, "Unknown count", List.of(), false, -1));
            assertEquals(1, store.tracks(URL).size());
            fixture.refresh(store, (source, cancellation) ->
                    new ProviderPlaylist(source, "Empty", List.of(), true, 0));
            assertTrue(store.tracks(URL).isEmpty());
            assertNotNull(store.playlist(URL));
        }
        try (IPlaylistStore reopened = fixture.open()) { assertTrue(reopened.tracks(URL).isEmpty()); }
    }

    @Test public void providerFailureAndWrongSourceNeverEraseMembershipOrBlockOtherProviders() throws Exception {
        Fixture fixture = new Fixture();
        try (IPlaylistStore store = fixture.open()) {
            store.putTrack(StoredTrack.pending("one", URL, track("one")));
            store.putPlaylist(new StoredPlaylist(OTHER, "Other", false, -1, 0));
            var report = fixture.refresh(store, (source, cancellation) -> {
                if (source.url().equals(URL)) throw new IOException("Provider unavailable");
                return new ProviderPlaylist(source, "Other updated", List.of(track("two")), true, 1);
            });
            assertEquals(new RemoteStoreRefresh.Report(1, 0, 1), report);
            assertEquals(List.of("Original 0/2", "Other 1/2"), fixture.progress);
            assertEquals("one", store.tracks(URL).get(0).key());
            assertEquals("Other updated", store.playlist(OTHER).name());
            var wrongSource = fixture.refresh(store, (source, cancellation) ->
                    new ProviderPlaylist("https://open.spotify.com/playlist/WRONG", "Wrong", List.of(), true, 0));
            assertEquals(new RemoteStoreRefresh.Report(0, 0, 2), wrongSource);
            assertEquals(1, store.tracks(URL).size());
            assertEquals(1, store.tracks(OTHER).size());
        }
    }

    @Test public void failedPlaylistWriteRestoresPriorMembershipAndMetadataBeforeReturningFailure() throws Exception {
        Fixture fixture = new Fixture();
        try (IPlaylistStore store = fixture.open()) {
            store.putTrack(StoredTrack.pending("one", URL, track("one")));
            StoredPlaylist before = store.playlist(URL);
            fixture.failNextPlaylistWrite = true;
            assertThrows(IOException.class, () -> fixture.refresh(store, (source, cancellation) ->
                    new ProviderPlaylist(source, "Changed", List.of(), true, 0)));
            assertEquals(before, store.playlist(URL));
            assertEquals("one", store.tracks(URL).get(0).key());
        }
        try (IPlaylistStore reopened = fixture.open()) { assertEquals(1, reopened.tracks(URL).size()); }
    }

    @Test public void cancellationAfterExtractionLeavesTheSavedSnapshotUntouched() throws Exception {
        Fixture fixture = new Fixture();
        AtomicBoolean cancelled = new AtomicBoolean();
        try (IPlaylistStore store = fixture.open()) {
            store.putTrack(StoredTrack.pending("one", URL, track("one")));
            IPlaylistImporter provider = (source, cancellation) -> {
                cancelled.set(true);
                return new ProviderPlaylist(source, "Empty", List.of(), true, 0);
            };
            assertThrows(InterruptedException.class, () ->
                    new RemoteStoreRefresh(fixture.saved(store), provider, () -> {
                        if (cancelled.get()) throw new InterruptedException();
                    }, (name, done, total) -> {}, 1, () -> {}).run(Long.MAX_VALUE));
            assertEquals(1, store.tracks(URL).size());
        }
    }

    @Test public void repeatedTracksRetainSeparateOccurrencesEvenWhenLegacyKeysHaveGaps() throws Exception {
        Fixture fixture = new Fixture();
        try (IPlaylistStore store = fixture.open()) {
            String gappedKey = StableIds.hash(URL + "\n" + track("one").identity()) + ":2";
            store.putTrack(StoredTrack.pending(gappedKey, URL, track("one"))
                    .completed("video", "../Music/one.mp3"));
            IPlaylistImporter provider = (source, cancellation) ->
                    new ProviderPlaylist(source, "Repeated", List.of(track("one"), track("one")), true, 2);
            fixture.refresh(store, provider);
            List<StoredTrack> tracks = store.tracks(URL);
            assertEquals(2, tracks.size());
            assertEquals(gappedKey, tracks.get(0).key());
            assertNotEquals(tracks.get(0).key(), tracks.get(1).key());
            assertEquals(StoredTrack.DOWNLOADED, tracks.get(0).status());
            fixture.refresh(store, provider);
            assertEquals(tracks, store.tracks(URL));
        }
    }

    @Test public void savedPlaylistsAreFreeForOtherJobsWhileAProviderIsReadAndNewerChangesAreKept() throws Exception {
        Fixture fixture = new Fixture();
        try (IPlaylistStore store = fixture.open()) {
            store.putPlaylist(new StoredPlaylist(OTHER, "Other", true, 1, 0));
            store.putTrack(StoredTrack.pending("old", URL, track("old")));

            var report = fixture.refresh(store, (source, cancellation) -> {
                assertFalse(fixture.inUse);
                if (source.url().equals(OTHER)) store.deletePlaylist(OTHER);
                else store.putTrack(StoredTrack.pending("synced", URL, track("synced")));
                return new ProviderPlaylist(source, "Read", List.of(track("old")), true, 1);
            });

            assertEquals(new RemoteStoreRefresh.Report(1, 0, 0), report);
            assertNull(store.playlist(OTHER));
            assertEquals(List.of("old", "synced"),
                    store.tracks(URL).stream().map(track -> track.track().trackId()).toList());
        }
    }

    @Test public void aStoppedRefreshContinuesWithThePlaylistsNotUpdatedSinceItWasAskedFor() throws Exception {
        Fixture fixture = new Fixture();
        try (IPlaylistStore store = fixture.open()) {
            store.putPlaylist(new StoredPlaylist(URL, "Done", false, 1, 100));
            store.putPlaylist(new StoredPlaylist(OTHER, "Left", true, 1, 99));

            var report = fixture.refresh(store, 100, 1, (source, cancellation) -> {
                assertEquals(OTHER, source.url());
                return new ProviderPlaylist(source, "Left", List.of(track("one")), true, 1);
            });

            assertEquals(new RemoteStoreRefresh.Report(2, 1, 0), report);
            assertEquals(List.of("Left 1/2"), fixture.progress);
        }
    }

    @Test public void playlistsAreReadAtTheSameTimeButSavedOneAfterAnother() throws Exception {
        Fixture fixture = new Fixture();
        CountDownLatch bothReading = new CountDownLatch(2);
        try (IPlaylistStore store = fixture.open()) {
            store.putPlaylist(new StoredPlaylist(OTHER, "Other", true, 1, 0));

            var report = fixture.refresh(store, Long.MAX_VALUE, 2, (source, cancellation) -> {
                bothReading.countDown();
                assertTrue(bothReading.await(10, TimeUnit.SECONDS));
                return new ProviderPlaylist(source, "Read", List.of(track("one")), true, 1);
            });

            assertEquals(new RemoteStoreRefresh.Report(2, 0, 0), report);
            assertEquals(1, store.tracks(URL).size());
            assertEquals(1, store.tracks(OTHER).size());
            assertTrue(fixture.progress.get(2).endsWith(" 1/2"));
        }
    }

    private static ProviderTrack track(String id) {
        return new ProviderTrack(id, id, "Artist", "", 1, 180, "");
    }

    private static final class Fixture {
        final Map<String, String> disk = new HashMap<>();
        final TrackBlacklist blacklist = new TrackBlacklist("");
        boolean failNextPlaylistWrite;
        boolean inUse;
        final ReentrantLock saving = new ReentrantLock();
        final List<String> progress = new java.util.ArrayList<>();

        Fixture() throws Exception {
            try (IPlaylistStore store = open()) {
                store.putPlaylist(new StoredPlaylist(URL, "Original", true, 1, 0).withLastSyncedAt(1234));
            }
        }

        IPlaylistStore open() throws IOException {
            return new CsvPlaylistStore(new ITextFiles() {
                @Override public String read(String name) { return disk.getOrDefault(name, ""); }
                @Override public void write(String name, String text) throws IOException {
                    if (failNextPlaylistWrite && CsvPlaylistStore.PLAYLIST_FILE.equals(name)) {
                        failNextPlaylistWrite = false;
                        throw new IOException("Write failed");
                    }
                    disk.put(name, text);
                }
            });
        }

        RemoteStoreRefresh.Report refresh(IPlaylistStore store, IPlaylistImporter provider) throws Exception {
            return refresh(store, Long.MAX_VALUE, 1, provider);
        }

        RemoteStoreRefresh.Report refresh(IPlaylistStore store, long since, int parallelism, IPlaylistImporter provider)
                throws Exception {
            return new RemoteStoreRefresh(saved(store), provider, () -> {},
                    (name, done, total) -> progress.add(name + " " + done + "/" + total), parallelism, () -> {}).run(since);
        }

        /** Lends the test's Store for each step and records whether it is in use. */
        RemoteStoreRefresh.IOpener saved(IPlaylistStore store) {
            return () -> {
                saving.lock();
                assertFalse(inUse);
                inUse = true;
                return new RemoteStoreRefresh.ISaved() {
                    @Override public IPlaylistStore store() { return store; }
                    @Override public TrackBlacklist blacklist() { return blacklist; }
                    @Override public void close() {
                        inUse = false;
                        saving.unlock();
                    }
                };
            };
        }
    }
}
