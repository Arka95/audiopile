package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Portable catalog export guards and fingerprints remain deterministic without Android storage. */
public class CatalogStoresTest {
    @Test public void exportGuardAllowsOnlyNonUsbEmptyOrPhoneOwnedCatalogs() {
        assertTrue(CatalogStores.isPortableExportSafe(false, false, false));
        assertTrue(CatalogStores.isPortableExportSafe(true, true, false));
        assertTrue(CatalogStores.isPortableExportSafe(true, false, true));
        assertFalse(CatalogStores.isPortableExportSafe(true, false, false));
    }

    @Test public void interruptedExportVersionsRemainRecognizedAsPhoneOwned() {
        assertTrue(PortableCatalogExports.owns("pending-version", "old-version", Set.of("pending-version")));
        assertTrue(PortableCatalogExports.owns("committed-version", "committed-version", Set.of()));
        assertFalse(PortableCatalogExports.owns("external-version", "old-version", Set.of("pending-version")));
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
