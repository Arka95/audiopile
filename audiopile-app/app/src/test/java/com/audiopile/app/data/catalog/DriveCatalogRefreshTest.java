package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** Offline reconciliation covers union, portable recovery, stable occurrences and explicit exclusions. */
public class DriveCatalogRefreshTest {
    @Test public void independentlyAddedPlaylistsSurviveUnionAndPortableRoundTrip() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvCatalogStore phone = store(new HashMap<>()); CsvCatalogStore csv = store(disk)) {
            phone.putPlaylist(playlist("phone"));
            csv.putPlaylist(playlist("csv"));
            CatalogMerge.merge(phone, csv, new SongBlacklist(""));
            assertEquals(List.of("phone", "csv"), phone.playlists().stream().map(CatalogPlaylist::url).toList());
            csv.copyFrom(phone);
            assertEquals(CatalogStores.renderedFingerprint(phone), CatalogStores.renderedFingerprint(csv));
        }
        try (CsvCatalogStore restored = store(disk)) {
            assertEquals(2, restored.playlists().size());
        }
    }

    @Test public void legacyCsvOccurrencesDoNotDuplicatePhoneSongsOrResetDownloadedCheckpoints() throws Exception {
        Map<String, String> disk = new HashMap<>();
        disk.put(CsvCatalogStore.SONG_FILE, """
                song_id,song_title,artist_name,playlist_url,playlist_position
                A,Track,Artist,source,1
                A,Track,Artist,source,2
                B,Other,Artist,source,3
                """);
        try (CsvCatalogStore phone = store(new HashMap<>()); CsvCatalogStore csv = store(disk)) {
            phone.putPlaylist(playlist("source").withDocument("local").withLastSyncedAt(123));
            CatalogSong downloaded = CatalogSong.pending("phone-key", "source", track("A"))
                    .completed("video", "../Music/A.m4a").markPublished();
            phone.putSong(downloaded);
            CatalogMerge.merge(phone, csv, new SongBlacklist(""));
            CatalogMerge.merge(phone, csv, new SongBlacklist(""));
            assertEquals(3, phone.songs("source").size());
            assertEquals(downloaded, phone.songs("source").get(0));
            assertEquals("local", phone.playlist("source").documentUri());
            assertEquals(123, phone.playlist("source").lastSyncedAt());
        }
    }

    @Test public void interruptedExportUnionKeepsSongsPresentOnEitherSide() throws Exception {
        try (CsvCatalogStore phone = store(new HashMap<>()); CsvCatalogStore csv = store(new HashMap<>())) {
            phone.putPlaylist(playlist("source"));
            phone.putSong(CatalogSong.pending("phone", "source", track("new")));
            csv.putPlaylist(playlist("source"));
            csv.putSong(CatalogSong.pending("csv", "source", track("older")));
            CatalogMerge.merge(phone, csv, new SongBlacklist(""));
            assertEquals(2, phone.songs("source").size());
            csv.copyFrom(phone);
            assertEquals(2, csv.songs("source").size());
        }
    }

    @Test public void portableDownloadsAreReusedAndBlacklistedRowsCannotResurrect() throws Exception {
        try (CsvCatalogStore phone = store(new HashMap<>()); CsvCatalogStore csv = store(new HashMap<>())) {
            phone.putPlaylist(playlist("source"));
            phone.putSong(CatalogSong.pending("phone-A", "source", track("A")));
            phone.putSong(CatalogSong.pending("phone-B", "source", track("B")));
            csv.putPlaylist(playlist("source"));
            csv.putSong(CatalogSong.pending("csv-A", "source", track("A")).completed("video", "../Music/A.m4a"));
            csv.putSong(CatalogSong.pending("csv-B", "source", track("B")).completed("video", "../Music/B.m4a"));
            SongBlacklist blacklist = new SongBlacklist("");
            blacklist.add(track("B"));
            CatalogMerge.merge(phone, csv, blacklist);
            assertEquals(1, phone.songs("source").size());
            assertEquals("phone-A", phone.songs("source").get(0).key());
            assertEquals("../Music/A.m4a", phone.downloaded(track("A")).localPath());
            assertNull(phone.downloaded(track("B")));
        }
    }

    @Test public void restoredEmptyDatabaseLoadsThePortableUnion() throws Exception {
        try (CsvCatalogStore phone = store(new HashMap<>()); CsvCatalogStore csv = store(new HashMap<>())) {
            csv.putPlaylist(playlist("source"));
            csv.putSong(CatalogSong.pending("key", "source", track("A")).completed("video", "../Music/A.m4a"));
            CatalogMerge.merge(phone, csv, new SongBlacklist(""));
            assertEquals(csv.playlists(), phone.playlists());
            assertEquals(csv.songs("source"), phone.songs("source"));
        }
    }

    @Test public void independentlyAllocatedKeysCannotOverwriteAnUnrelatedSong() throws Exception {
        try (CsvCatalogStore phone = store(new HashMap<>()); CsvCatalogStore csv = store(new HashMap<>())) {
            phone.putPlaylist(playlist("source"));
            phone.putSong(CatalogSong.pending("shared-key", "source", track("A")));
            csv.putPlaylist(playlist("source"));
            csv.putSong(CatalogSong.pending("shared-key", "source", track("B")));
            CatalogMerge.merge(phone, csv, new SongBlacklist(""));
            CatalogMerge.merge(phone, csv, new SongBlacklist(""));
            assertEquals(List.of("A", "B"),
                    phone.songs("source").stream().map(song -> song.track().songId()).toList());
            assertEquals(2, phone.songs("source").stream().map(CatalogSong::key).distinct().count());
        }
    }

    @Test public void invalidCsvIsRejectedBeforeReconciliation() {
        assertThrows(DriveCatalogRefresh.InvalidDriveCatalogException.class,
                () -> DriveCatalogRefresh.parseSnapshot("playlist_name,playlist_url\nRemote,source\n",
                        "song_title,playlist_url\nTrack,\n"));
    }

    @Test public void emptyRestoredCatalogAndPendingDeletionRemainDistinguishableForBootstrap() {
        assertFalse(DriveCatalogRefresh.hasUnexportedChanges(false, true, null, "baseline"));
        assertTrue(DriveCatalogRefresh.hasUnexportedChanges(true, true, "empty", "baseline"));
        assertFalse(DriveCatalogRefresh.hasUnexportedChanges(true, false, "baseline", "baseline"));
    }

    private static CatalogPlaylist playlist(String url) {
        return new CatalogPlaylist(url, url, "", false, -1, 0);
    }

    private static RemoteTrack track(String id) {
        return new RemoteTrack(id, "Track", "Artist", "", 1, -1, "");
    }

    private static CsvCatalogStore store(Map<String, String> disk) throws IOException {
        return new CsvCatalogStore(new CsvCatalogStore.Files() {
            public String read(String name) { return disk.getOrDefault(name, ""); }
            public void write(String name, String text) { disk.put(name, text); }
        });
    }
}
