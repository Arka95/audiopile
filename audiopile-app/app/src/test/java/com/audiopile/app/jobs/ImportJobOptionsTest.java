package com.audiopile.app.jobs;

import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.importing.audio.AudioFormat;
import com.audiopile.app.importing.audio.AudioSettings;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.store.PlaylistStores;

import org.junit.Test;

import static org.junit.Assert.*;

/** Saved app preferences become the equivalent core options. */
public class ImportJobOptionsTest {
    @Test public void backendAudioAndFlagsCarryOver() {
        PlaylistImportJob.Options options = ImportJobOptions.of(CatalogStores.Backend.CSV,
                new AudioSettings(AudioFormat.WEBM, 256, true), 4, true);

        assertEquals(PlaylistStores.Backend.CSV, options.backend());
        assertEquals(com.audiopile.core.model.AudioFormat.WEBM, options.audio().format());
        assertEquals(256, options.audio().bitrateKbps());
        assertTrue(options.audio().downloadCoverArt());
        assertEquals(4, options.parallelDownloads());
        assertTrue(options.retryOnly());
    }

    @Test public void sqliteBackendAndDefaultsMapToTheirCounterparts() {
        PlaylistImportJob.Options options = ImportJobOptions.of(CatalogStores.Backend.SQLITE,
                new AudioSettings(AudioFormat.M4A, 192), 1, false);

        assertEquals(PlaylistStores.Backend.SQLITE, options.backend());
        assertEquals(com.audiopile.core.model.AudioFormat.M4A, options.audio().format());
        assertFalse(options.audio().downloadCoverArt());
        assertFalse(options.retryOnly());
    }
}
