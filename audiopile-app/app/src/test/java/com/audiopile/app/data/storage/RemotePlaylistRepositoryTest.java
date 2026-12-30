package com.audiopile.app.data.storage;

import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;

import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** Exercises Store-backed browsing without Android storage, network calls or downloaded media. */
public class RemotePlaylistRepositoryTest {
    private static final String APPLE = "https://music.apple.com/us/playlist/name/pl.one";
    private static final String SPOTIFY = "https://open.spotify.com/playlist/ONE";

    @Test public void unpublishedPlaylistsHaveIndependentIdentitiesAndActualTrackCounts() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (IPlaylistStore store = open(disk)) {
            store.putPlaylist(new StoredPlaylist(APPLE, "Same name", "", false, 200, 1));
            store.putPlaylist(new StoredPlaylist(SPOTIFY, "Same name", "", true, 0, 1));
            store.putTrack(track("first", 1));
            store.putTrack(track("repeat", 2));
        }
        List<PlaylistSummary> summaries = repository(disk).loadPlaylistSummaries();
        assertEquals(2, summaries.size());
        assertTrue(summaries.get(0).isRemote());
        assertEquals(2, summaries.get(0).getTrackCount());
        assertEquals(0, summaries.get(1).getTrackCount());
        assertEquals(Provider.APPLE, summaries.get(0).getRemotePlaylist().type());
        assertNotEquals(summaries.get(0).getIdentity(), summaries.get(1).getIdentity());
        assertEquals("", summaries.get(0).getDocumentUri());
    }

    @Test public void remoteTracksIncludePendingOccurrencesInSourceOrder() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (IPlaylistStore store = open(disk)) {
            store.putPlaylist(new StoredPlaylist(APPLE, "Remote", "", true, 3, 0));
            store.putTrack(track("third", 3));
            store.putTrack(track("first", 1).completed("video", "../Music/song.mp3"));
            store.putTrack(track("second", 2));
        }
        List<PlaylistEntry> tracks = repository(disk).loadPlaylist(APPLE).getEntries();
        assertEquals(List.of("first", "second", "third"), tracks.stream().map(PlaylistEntry::getImportKey).toList());
        assertEquals("../Music/song.mp3", tracks.get(0).getPath());
        assertEquals("", tracks.get(1).getPath());
        assertEquals("Artist", tracks.get(2).getArtist());
    }

    @Test public void missingPlaylistAndUnreadableStoreProduceStorageErrors() {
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

    private static StoredTrack track(String key, int position) {
        return StoredTrack.pending(key, APPLE,
                new ProviderTrack("ID", "Title", "Artist", "Album", position, 120, ""));
    }

    private static RemotePlaylistRepository repository(Map<String, String> disk) {
        return new RemotePlaylistRepository(() -> open(disk));
    }

    private static IPlaylistStore open(Map<String, String> disk) throws IOException {
        return new CsvPlaylistStore(new ITextFiles() {
            public String read(String name) { return disk.getOrDefault(name, ""); }
            public void write(String name, String text) { disk.put(name, text); }
        });
    }
}
