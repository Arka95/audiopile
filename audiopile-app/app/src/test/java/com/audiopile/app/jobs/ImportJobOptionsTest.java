package com.audiopile.app.jobs;

import com.audiopile.app.importing.audio.AudioFormat;
import com.audiopile.app.importing.audio.AudioSettings;
import com.audiopile.core.PlaylistImportJob;

import org.junit.Test;

import static org.junit.Assert.*;

/** Saved app preferences become the equivalent core options. */
public class ImportJobOptionsTest {
    @Test public void audioAndFlagsCarryOver() {
        PlaylistImportJob.Options options = ImportJobOptions.of(
                new AudioSettings(AudioFormat.WEBM, 256, true), 4, true);

        assertEquals(com.audiopile.core.model.AudioFormat.WEBM, options.audio().format());
        assertEquals(256, options.audio().bitrateKbps());
        assertTrue(options.audio().downloadCoverArt());
        assertEquals(4, options.parallelDownloads());
        assertTrue(options.retryOnly());
    }

    @Test public void defaultsMapToTheirCounterparts() {
        PlaylistImportJob.Options options = ImportJobOptions.of(
                new AudioSettings(AudioFormat.M4A, 192), 1, false);

        assertEquals(com.audiopile.core.model.AudioFormat.M4A, options.audio().format());
        assertFalse(options.audio().downloadCoverArt());
        assertFalse(options.retryOnly());
    }
}
