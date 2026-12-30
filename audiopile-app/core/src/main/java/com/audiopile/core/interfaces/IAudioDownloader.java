package com.audiopile.core.interfaces;

import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.util.Set;

/** Finds and downloads the audio for one track; one instance serves one track attempt sequence. */
public interface IAudioDownloader extends AutoCloseable {
    String search(ProviderTrack track, int variant, Set<String> excluded) throws Exception;

    File download(ProviderTrack track, String url, boolean fresh) throws Exception;

    boolean quarantineInvalidSource() throws Exception;

    default boolean coverArtEnabled() { return false; }

    default byte[] coverArt(ProviderTrack track) throws Exception { return null; }

    @Override default void close() throws Exception {}
}
