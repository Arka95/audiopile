package com.audiopile.app.data.storage;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CsvCatalogStore;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.importing.RemoteTrack;

import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** Exercises catalog-backed browsing without Android storage, network calls or downloaded media. */
public class RemotePlaylistRepositoryTest {
    private static final String APPLE = "https://music.apple.com/us/playlist/name/pl.one";
    private static final String SPOTIFY = "https://open.spotify.com/playlist/ONE";

    @Test public void unpublishedPlaylistsHaveIndependentIdentitiesAndActualSongCounts() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvCatalogStore store = open(disk)) {
            store.putPlaylist(new CatalogPlaylist(APPLE, "Same name", "", false, 200, 1));
            store.putPlaylist(new CatalogPlaylist(SPOTIFY, "Same name", "", true, 0, 1));
            store.putSong(song("first", 1));
            store.putSong(song("repeat", 2));
        }
        List<PlaylistSummary> summaries = repository(disk).loadPlaylistSummaries();
        assertEquals(2, summaries.size());
        assertTrue(summaries.get(0).isRemote());
        assertEquals(2, summaries.get(0).getSongCount());
        assertEquals(0, summaries.get(1).getSongCount());
        assertEquals(PlaylistType.APPLE, summaries.get(0).getRemotePlaylist().type());
        assertNotEquals(summaries.get(0).getIdentity(), summaries.get(1).getIdentity());
        assertEquals("", summaries.get(0).getDocumentUri());
    }

    @Test public void remoteSongsIncludePendingOccurrencesInSourceOrder() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvCatalogStore store = open(disk)) {
            store.putPlaylist(new CatalogPlaylist(APPLE, "Remote", "", true, 3, 0));
            store.putSong(song("third", 3));
            store.putSong(song("first", 1).completed("video", "../Music/song.mp3"));
            store.putSong(song("second", 2));
        }
        List<PlaylistEntry> songs = repository(disk).loadPlaylist(APPLE).getEntries();
        assertEquals(List.of("first", "second", "third"), songs.stream().map(PlaylistEntry::getImportKey).toList());
        assertEquals("../Music/song.mp3", songs.get(0).getPath());
        assertEquals("", songs.get(1).getPath());
        assertEquals("Artist", songs.get(2).getArtist());
    }

    @Test public void missingPlaylistAndUnreadableCatalogProduceStorageErrors() {
        assertThrows(StorageException.class, () -> repository(new HashMap<>()).loadPlaylist(APPLE));
        RemotePlaylistRepository unavailable = new RemotePlaylistRepository(() -> {
            throw new IOException("Unavailable");
        });
        assertThrows(StorageException.class, unavailable::loadPlaylistSummaries);
        assertThrows(StorageException.class, () -> unavailable.loadPlaylist(APPLE));
        RemotePlaylistRepository revoked = new RemotePlaylistRepository(() -> {
            throw new SecurityException("Grant revoked");
        });
        assertThrows(StorageException.class, revoked::loadPlaylistSummaries);
        assertThrows(StorageException.class, () -> revoked.loadPlaylist(APPLE));
    }

    private static CatalogSong song(String key, int position) {
        return CatalogSong.pending(key, APPLE,
                new RemoteTrack("ID", "Title", "Artist", "Album", position, 120, ""));
    }

    private static RemotePlaylistRepository repository(Map<String, String> disk) {
        return new RemotePlaylistRepository(() -> open(disk));
    }

    private static CsvCatalogStore open(Map<String, String> disk) throws IOException {
        return new CsvCatalogStore(new CsvCatalogStore.Files() {
            public String read(String name) { return disk.getOrDefault(name, ""); }
            public void write(String name, String text) { disk.put(name, text); }
        });
    }
}
