package com.audiopile.core.store;

import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.*;
/** Offline reconciliation covers union, portable recovery, stable occurrences and explicit exclusions. */
public class DriveStoreRefreshTest {
    @Test public void independentlyAddedPlaylistsSurviveUnionAndPortableRoundTrip() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvPlaylistStore phone = store(new HashMap<>()); CsvPlaylistStore csv = store(disk)) {
            phone.putPlaylist(playlist("phone"));
            csv.putPlaylist(playlist("csv"));
            StoreMerge.merge(phone, csv, new TrackBlacklist(""));
            assertEquals(List.of("phone", "csv"), phone.playlists().stream().map(StoredPlaylist::url).toList());
            csv.copyFrom(phone);
            assertEquals(PlaylistStores.renderedFingerprint(phone), PlaylistStores.renderedFingerprint(csv));
        }
        try (CsvPlaylistStore restored = store(disk)) {
            assertEquals(2, restored.playlists().size());
        }
    }

    @Test public void legacyCsvOccurrencesDoNotDuplicatePhoneTracksOrResetDownloadedCheckpoints() throws Exception {
        Map<String, String> disk = new HashMap<>();
        disk.put(CsvPlaylistStore.TRACK_FILE, """
                song_id,song_title,artist_name,playlist_url,playlist_position
                A,Track,Artist,source,1
                A,Track,Artist,source,2
                B,Other,Artist,source,3
                """);
        try (CsvPlaylistStore phone = store(new HashMap<>()); CsvPlaylistStore csv = store(disk)) {
            phone.putPlaylist(playlist("source").withDocument("local").withLastSyncedAt(123));
            StoredTrack downloaded = StoredTrack.pending("phone-key", "source", track("A"))
                    .completed("video", "../Music/A.m4a").markPublished();
            phone.putTrack(downloaded);
            StoreMerge.merge(phone, csv, new TrackBlacklist(""));
            StoreMerge.merge(phone, csv, new TrackBlacklist(""));
            assertEquals(3, phone.tracks("source").size());
            assertEquals(downloaded, phone.tracks("source").get(0));
            assertEquals("local", phone.playlist("source").documentUri());
            assertEquals(123, phone.playlist("source").lastSyncedAt());
        }
    }

    @Test public void interruptedExportUnionKeepsTracksPresentOnEitherSide() throws Exception {
        try (CsvPlaylistStore phone = store(new HashMap<>()); CsvPlaylistStore csv = store(new HashMap<>())) {
            phone.putPlaylist(playlist("source"));
            phone.putTrack(StoredTrack.pending("phone", "source", track("new")));
            csv.putPlaylist(playlist("source"));
            csv.putTrack(StoredTrack.pending("csv", "source", track("older")));
            StoreMerge.merge(phone, csv, new TrackBlacklist(""));
            assertEquals(2, phone.tracks("source").size());
            csv.copyFrom(phone);
            assertEquals(2, csv.tracks("source").size());
        }
    }

    @Test public void portableDownloadsAreReusedAndBlacklistedRowsCannotResurrect() throws Exception {
        try (CsvPlaylistStore phone = store(new HashMap<>()); CsvPlaylistStore csv = store(new HashMap<>())) {
            phone.putPlaylist(playlist("source"));
            phone.putTrack(StoredTrack.pending("phone-A", "source", track("A")));
            phone.putTrack(StoredTrack.pending("phone-B", "source", track("B")));
            csv.putPlaylist(playlist("source"));
            csv.putTrack(StoredTrack.pending("csv-A", "source", track("A")).completed("video", "../Music/A.m4a"));
            csv.putTrack(StoredTrack.pending("csv-B", "source", track("B")).completed("video", "../Music/B.m4a"));
            TrackBlacklist blacklist = new TrackBlacklist("");
            blacklist.add(track("B"));
            StoreMerge.merge(phone, csv, blacklist);
            assertEquals(1, phone.tracks("source").size());
            assertEquals("phone-A", phone.tracks("source").get(0).key());
            assertEquals("../Music/A.m4a", phone.downloaded(track("A")).localPath());
            assertNull(phone.downloaded(track("B")));
        }
    }

    @Test public void restoredEmptyDatabaseLoadsThePortableUnion() throws Exception {
        try (CsvPlaylistStore phone = store(new HashMap<>()); CsvPlaylistStore csv = store(new HashMap<>())) {
            csv.putPlaylist(playlist("source"));
            csv.putTrack(StoredTrack.pending("key", "source", track("A")).completed("video", "../Music/A.m4a"));
            StoreMerge.merge(phone, csv, new TrackBlacklist(""));
            assertEquals(csv.playlists(), phone.playlists());
            assertEquals(csv.tracks("source"), phone.tracks("source"));
        }
    }

    @Test public void independentlyAllocatedKeysCannotOverwriteAnUnrelatedTrack() throws Exception {
        try (CsvPlaylistStore phone = store(new HashMap<>()); CsvPlaylistStore csv = store(new HashMap<>())) {
            phone.putPlaylist(playlist("source"));
            phone.putTrack(StoredTrack.pending("shared-key", "source", track("A")));
            csv.putPlaylist(playlist("source"));
            csv.putTrack(StoredTrack.pending("shared-key", "source", track("B")));
            StoreMerge.merge(phone, csv, new TrackBlacklist(""));
            StoreMerge.merge(phone, csv, new TrackBlacklist(""));
            assertEquals(List.of("A", "B"),
                    phone.tracks("source").stream().map(track -> track.track().trackId()).toList());
            assertEquals(2, phone.tracks("source").stream().map(StoredTrack::key).distinct().count());
        }
    }

    @Test public void invalidCsvIsRejectedBeforeReconciliation() {
        assertThrows(DriveStoreRefresh.InvalidDriveStoreException.class,
                () -> DriveStoreRefresh.parseSnapshot("playlist_name,playlist_url\nRemote,source\n",
                        "song_title,playlist_url\nTrack,\n"));
    }

    @Test public void emptyRestoredStoreAndPendingDeletionRemainDistinguishableForBootstrap() {
        assertFalse(DriveStoreRefresh.hasUnexportedChanges(false, true, null, "baseline"));
        assertTrue(DriveStoreRefresh.hasUnexportedChanges(true, true, "empty", "baseline"));
        assertFalse(DriveStoreRefresh.hasUnexportedChanges(true, false, "baseline", "baseline"));
    }

    private static StoredPlaylist playlist(String url) {
        return new StoredPlaylist(url, url, "", false, -1, 0);
    }

    private static ProviderTrack track(String id) {
        return new ProviderTrack(id, "Track", "Artist", "", 1, -1, "");
    }

    private static CsvPlaylistStore store(Map<String, String> disk) throws IOException {
        return new CsvPlaylistStore(new ITextFiles() {
            public String read(String name) { return disk.getOrDefault(name, ""); }
            public void write(String name, String text) { disk.put(name, text); }
        });
    }
}
