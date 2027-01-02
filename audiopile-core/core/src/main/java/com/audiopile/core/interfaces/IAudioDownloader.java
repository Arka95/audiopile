package com.audiopile.core.interfaces;

import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.util.Set;

/**
 * Finds and downloads the audio for one track; one instance serves one track attempt sequence.
 *
 * <p>Implemented by the downloader module in core (the YouTube downloader). The import workflow calls it
 * from a single worker at a time per instance, but different instances may run in parallel on different
 * threads. All methods block (network and disk I/O) and must observe cancellation by throwing
 * {@link InterruptedException}. A downloader owns its partial output files until {@link #close()}, so the
 * caller must copy or publish a returned file before closing.
 */
public interface IAudioDownloader extends AutoCloseable {
    /**
     * Chooses the source page for the track's audio.
     *
     * @param track the track to match
     * @param variant 0 for the first attempt; higher values ask for a different, looser match on retries
     * @param excluded source URLs already tried and rejected, which must not be returned again
     * @return the canonical source URL
     * @throws Exception when no match exists, the title is blank, the source is unavailable or work was cancelled
     */
    String search(ProviderTrack track, int variant, Set<String> excluded) throws Exception;

    /**
     * Downloads the audio of {@code url} into the downloader's work folder and tags it with the track data.
     *
     * @param fresh true to discard any partial or earlier output and start over; false may resume a partial transfer
     * @return the finished audio file, owned by the downloader (copy it before {@link #close()})
     * @throws Exception when the source cannot be fetched or verified, or work was cancelled
     */
    File download(ProviderTrack track, String url, boolean fresh) throws Exception;

    /**
     * Moves the last downloaded file out of the way when it failed verification, so a fresh download can follow.
     *
     * @return true if a file was quarantined; false when there was nothing invalid to move
     */
    boolean quarantineInvalidSource() throws Exception;

    /** Whether the user asked for cover art; implementations that cannot load cover art keep the default false. */
    default boolean coverArtEnabled() { return false; }

    /**
     * Loads the track's cover art independently of any audio download.
     *
     * @return the picture bytes, or {@code null} when cover art is disabled or none exists
     */
    default byte[] coverArt(ProviderTrack track) throws Exception { return null; }

    /** Releases the work files and connections the downloader owns; the default does nothing. */
    @Override default void close() throws Exception {}
}
