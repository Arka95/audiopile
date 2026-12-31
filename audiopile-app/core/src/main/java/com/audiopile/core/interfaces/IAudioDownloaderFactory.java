package com.audiopile.core.interfaces;

import com.audiopile.core.model.ProviderTrack;
import java.util.function.IntConsumer;

/**
 * Opens an {@link IAudioDownloader} for each track and can cancel all downloaders it opened.
 *
 * <p>Implemented by the downloader module in core (it owns the shared network engines). Called from the
 * import workflow's download workers, so {@code open} may be invoked concurrently from several threads and
 * {@code cancel} from any thread (for example the UI or a shutdown hook) while downloads are running.
 */
public interface IAudioDownloaderFactory {
    /**
     * Creates a downloader dedicated to one track.
     *
     * @param percent receives download progress 0-100; may be called from the downloading thread
     * @throws Exception when the downloader cannot be prepared or the factory was already cancelled
     */
    IAudioDownloader open(ProviderTrack track, IntConsumer percent) throws Exception;

    /** Interrupts every downloader this factory opened so blocked calls end with {@link InterruptedException}; the default does nothing. */
    default void cancel() {}
}
