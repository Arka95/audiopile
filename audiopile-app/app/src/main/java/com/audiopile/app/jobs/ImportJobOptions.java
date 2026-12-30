package com.audiopile.app.jobs;

import com.audiopile.app.importing.audio.AudioSettings;
import com.audiopile.core.PlaylistImportJob;

/**
 * Translates the app's saved import preferences into core's {@link PlaylistImportJob.Options}.
 *
 * <p>Responsible only for the type bridge: the app still keeps its own Audio settings type (the recommendations
 * code and Settings screen use it), so it is converted by its saved text value, which both sides define
 * identically. Pure Java, tested on the JVM.
 */
public final class ImportJobOptions {
    private ImportJobOptions() {}

    /**
     * Builds the options for one run from the already read preferences. The Audio format and bitrate go through
     * core's own validation, so an unknown saved value falls back to the same defaults as the app's settings.
     */
    public static PlaylistImportJob.Options of(AudioSettings audio, int parallelDownloads, boolean retryOnly) {
        return new PlaylistImportJob.Options(
                com.audiopile.core.model.AudioSettings.restore(
                        audio.format().extension(), audio.bitrateKbps(), audio.downloadArtwork()),
                parallelDownloads, retryOnly);
    }
}
