package com.audiopile.core.store;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
/** Portable store export guards and fingerprints remain deterministic without Android storage. */
public class PlaylistStoresTest {
    @Test public void migratingToTheSameBackendLeavesTheStoreAlone() throws Exception {
        PlaylistStores.migrate(null, PlaylistStores.Backend.SQLITE, PlaylistStores.Backend.SQLITE);
        PlaylistStores.migrate(null, PlaylistStores.Backend.CSV, PlaylistStores.Backend.CSV);
    }

    @Test public void exportGuardAllowsOnlyNonUsbEmptyOrPhoneOwnedStores() {
        assertTrue(PlaylistStores.isPortableExportSafe(false, false, false));
        assertTrue(PlaylistStores.isPortableExportSafe(true, true, false));
        assertTrue(PlaylistStores.isPortableExportSafe(true, false, true));
        assertFalse(PlaylistStores.isPortableExportSafe(true, false, false));
    }

    @Test public void anEmptyPhoneStoreWithPendingDeletionIsNotRepopulatedFromTheDrive() {
        assertFalse(PlaylistStores.shouldBootstrap(true, true));
        assertTrue(PlaylistStores.shouldBootstrap(true, false));
        assertFalse(PlaylistStores.shouldBootstrap(false, false));
    }

    @Test public void interruptedExportVersionsRemainRecognizedAsPhoneOwned() {
        assertTrue(PortableStoreExport.owns("pending-version", "old-version", Set.of("pending-version")));
        assertTrue(PortableStoreExport.owns("committed-version", "committed-version", Set.of()));
        assertFalse(PortableStoreExport.owns("external-version", "old-version", Set.of("pending-version")));
    }

    @Test public void preflightDistinguishesInvalidExternalAndDivergedStores() throws Exception {
        String playlists = "playlist_name,playlist_url\nRemote,source\n";
        String validTracks = "song_title,playlist_url\nTrack,source\n";
        String invalidTracks = "song_title,playlist_url\nTrack,\n";
        var changed = assertThrows(PlaylistStores.PortableStoreConflictException.class,
                () -> PlaylistStores.requirePortableExportSafe(true, playlists, validTracks, false, false));
        var invalid = assertThrows(PlaylistStores.PortableStoreConflictException.class,
                () -> PlaylistStores.requirePortableExportSafe(true, playlists, invalidTracks, false, false));
        var diverged = assertThrows(PlaylistStores.PortableStoreConflictException.class,
                () -> PlaylistStores.requirePortableExportSafe(true, playlists, validTracks, false, true));
        assertEquals(PlaylistStores.PortableConflict.EXTERNAL_CHANGE, changed.conflict());
        assertEquals(PlaylistStores.PortableConflict.INVALID_CSV, invalid.conflict());
        assertEquals(PlaylistStores.PortableConflict.DIVERGED, diverged.conflict());
        PlaylistStores.requirePortableExportSafe(true, playlists, validTracks, true, true);
        PlaylistStores.requirePortableExportSafe(true, "", "", false, true);
    }

    @Test public void storeMutationsAreRejectedWhenPendingChangeCannotBeRecorded() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvPlaylistStore delegate = new CsvPlaylistStore(memoryFiles(disk));
             IPlaylistStore tracked = new ChangeTrackingPlaylistStore(delegate, () -> {
                 throw new IOException("Unable to record pending change");
             })) {
            assertThrows(IOException.class, () -> tracked.putPlaylist(
                    new StoredPlaylist("source", "Name", "", false, -1, 0)));
            assertNull(delegate.playlist("source"));
            assertTrue(disk.isEmpty());
        }
    }

    @Test public void storeWritesAndDeletionMarkThePhoneStoreDirty() throws Exception {
        Map<String, String> disk = new HashMap<>();
        int[] marked = {0};
        try (IPlaylistStore tracked = new ChangeTrackingPlaylistStore(
                new CsvPlaylistStore(memoryFiles(disk)), () -> marked[0]++)) {
            tracked.putPlaylist(new StoredPlaylist("source", "Name", "", true, 1, 0));
            tracked.putTrack(StoredTrack.pending("one", "source",
                    new ProviderTrack("id", "Track", "", "", 0, 0, "")));
            tracked.deletePlaylist("source");
            assertEquals(3, marked[0]);
            assertTrue(tracked.playlists().isEmpty());
        }
    }

    @Test public void renderedFingerprintMatchesThePortableCsvExport() throws Exception {
        Map<String, String> sourceFiles = new HashMap<>();
        Map<String, String> exportedFiles = new HashMap<>();
        try (CsvPlaylistStore source = new CsvPlaylistStore(memoryFiles(sourceFiles))) {
            String url = "https://example.com/playlist";
            source.putPlaylist(new StoredPlaylist(url, "Playlist", "document", false, -1, 0));
            source.putTrack(StoredTrack.pending("track-key", url,
                    new ProviderTrack("track-id", "Track", "Artist", "Album", 0, 180, "https://example.com/track")));

            try (CsvPlaylistStore exported = new CsvPlaylistStore(memoryFiles(exportedFiles))) {
                exported.copyFrom(source);
            }

            String expected = PlaylistStores.fingerprint(
                    PortableStoreExport.hash(exportedFiles.get(CsvPlaylistStore.PLAYLIST_FILE)),
                    PortableStoreExport.hash(exportedFiles.get(CsvPlaylistStore.TRACK_FILE)));
            assertEquals(expected, PlaylistStores.renderedFingerprint(source));
        }
    }

    private static ITextFiles memoryFiles(Map<String, String> files) {
        return new ITextFiles() {
            @Override public String read(String name) { return files.getOrDefault(name, ""); }
            @Override public void write(String name, String text) { files.put(name, text); }
        };
    }
}
