package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

import org.junit.Test;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Portable catalog export guards and fingerprints remain deterministic without Android storage. */
public class CatalogStoresTest {
    @Test public void exportGuardAllowsOnlyNonUsbEmptyOrPhoneOwnedCatalogs() {
        assertTrue(CatalogStores.isPortableExportSafe(false, false, false));
        assertTrue(CatalogStores.isPortableExportSafe(true, true, false));
        assertTrue(CatalogStores.isPortableExportSafe(true, false, true));
        assertFalse(CatalogStores.isPortableExportSafe(true, false, false));
    }

    @Test public void anEmptyPhoneCatalogWithPendingDeletionIsNotRepopulatedFromTheDrive() {
        assertFalse(CatalogStores.shouldBootstrap(true, true));
        assertTrue(CatalogStores.shouldBootstrap(true, false));
        assertFalse(CatalogStores.shouldBootstrap(false, false));
    }

    @Test public void interruptedExportVersionsRemainRecognizedAsPhoneOwned() {
        assertTrue(PortableCatalogExports.owns("pending-version", "old-version", Set.of("pending-version")));
        assertTrue(PortableCatalogExports.owns("committed-version", "committed-version", Set.of()));
        assertFalse(PortableCatalogExports.owns("external-version", "old-version", Set.of("pending-version")));
    }

    @Test public void preflightDistinguishesInvalidExternalAndDivergedCatalogs() throws Exception {
        String playlists = "playlist_name,playlist_url\nRemote,source\n";
        String validSongs = "song_title,playlist_url\nTrack,source\n";
        String invalidSongs = "song_title,playlist_url\nTrack,\n";
        var changed = assertThrows(CatalogStores.PortableCatalogConflictException.class,
                () -> CatalogStores.requirePortableExportSafe(true, playlists, validSongs, false, false));
        var invalid = assertThrows(CatalogStores.PortableCatalogConflictException.class,
                () -> CatalogStores.requirePortableExportSafe(true, playlists, invalidSongs, false, false));
        var diverged = assertThrows(CatalogStores.PortableCatalogConflictException.class,
                () -> CatalogStores.requirePortableExportSafe(true, playlists, validSongs, false, true));
        assertEquals(CatalogStores.PortableConflict.EXTERNAL_CHANGE, changed.conflict());
        assertEquals(CatalogStores.PortableConflict.INVALID_CSV, invalid.conflict());
        assertEquals(CatalogStores.PortableConflict.DIVERGED, diverged.conflict());
        CatalogStores.requirePortableExportSafe(true, playlists, validSongs, true, true);
        CatalogStores.requirePortableExportSafe(true, "", "", false, true);
    }

    @Test public void catalogMutationsAreRejectedWhenPendingChangeCannotBeRecorded() throws Exception {
        Map<String, String> disk = new HashMap<>();
        try (CsvCatalogStore delegate = new CsvCatalogStore(memoryFiles(disk));
             CatalogStore tracked = new ChangeTrackedCatalogStore(delegate, () -> {
                 throw new IOException("Unable to record pending change");
             })) {
            assertThrows(IOException.class, () -> tracked.putPlaylist(
                    new CatalogPlaylist("source", "Name", "", false, -1, 0)));
            assertNull(delegate.playlist("source"));
            assertTrue(disk.isEmpty());
        }
    }

    @Test public void catalogWritesAndDeletionMarkThePhoneCatalogDirty() throws Exception {
        Map<String, String> disk = new HashMap<>();
        int[] marked = {0};
        try (CatalogStore tracked = new ChangeTrackedCatalogStore(
                new CsvCatalogStore(memoryFiles(disk)), () -> marked[0]++)) {
            tracked.putPlaylist(new CatalogPlaylist("source", "Name", "", true, 1, 0));
            tracked.putSong(CatalogSong.pending("one", "source",
                    new RemoteTrack("id", "Track", "", "", 0, 0, "")));
            tracked.deletePlaylist("source");
            assertEquals(3, marked[0]);
            assertTrue(tracked.playlists().isEmpty());
        }
    }

    @Test public void renderedFingerprintMatchesThePortableCsvExport() throws Exception {
        Map<String, String> sourceFiles = new HashMap<>();
        Map<String, String> exportedFiles = new HashMap<>();
        try (CsvCatalogStore source = new CsvCatalogStore(memoryFiles(sourceFiles))) {
            String url = "https://example.com/playlist";
            source.putPlaylist(new CatalogPlaylist(url, "Playlist", "document", false, -1, 0));
            source.putSong(CatalogSong.pending("song-key", url,
                    new RemoteTrack("song-id", "Track", "Artist", "Album", 0, 180, "https://example.com/song")));

            try (CsvCatalogStore exported = new CsvCatalogStore(memoryFiles(exportedFiles))) {
                exported.copyFrom(source);
            }

            String expected = CatalogStores.fingerprint(
                    PortableCatalogExports.hash(exportedFiles.get(CsvCatalogStore.PLAYLIST_FILE)),
                    PortableCatalogExports.hash(exportedFiles.get(CsvCatalogStore.SONG_FILE)));
            assertEquals(expected, CatalogStores.renderedFingerprint(source));
        }
    }

    private static CsvCatalogStore.Files memoryFiles(Map<String, String> files) {
        return new CsvCatalogStore.Files() {
            @Override public String read(String name) { return files.getOrDefault(name, ""); }
            @Override public void write(String name, String text) { files.put(name, text); }
        };
    }
}
