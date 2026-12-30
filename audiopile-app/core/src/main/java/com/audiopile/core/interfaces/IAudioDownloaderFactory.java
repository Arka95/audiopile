package com.audiopile.core.interfaces;

import com.audiopile.core.model.ProviderTrack;
import java.util.function.IntConsumer;

/** Opens an {@link IAudioDownloader} for each track and can cancel all downloaders it opened. */
public interface IAudioDownloaderFactory {
    IAudioDownloader open(ProviderTrack track, IntConsumer percent) throws Exception;

    default void cancel() {}

    /** Whether closing a downloader releases resources that this factory created for it. */
    default boolean ownsChildren() { return true; }
}
