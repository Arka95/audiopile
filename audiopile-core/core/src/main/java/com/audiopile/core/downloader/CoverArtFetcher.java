package com.audiopile.core.downloader;

import com.audiopile.core.image.CoverArtResizer;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.io.IOException;

/**
 * Fetches pictures by address and returns them ready to embed, with the limits and the caching of
 * {@link CoverArtLoader}. It owns its cache folder, which closing removes.
 */
public final class CoverArtFetcher implements AutoCloseable {
    private static final ProviderTrack NO_TRACK = new ProviderTrack("", "", "", "", 0, -1, "");
    private final CoverArtLoader.Cache cache;
    private final CoverArtLoader loader;

    /** Keeps fetched pictures in a temporary folder inside {@code workDirectory}, created on first use. */
    public CoverArtFetcher(File workDirectory, ICancellation cancellation, ImportMetrics metrics) {
        cache = new CoverArtLoader.Cache(workDirectory);
        loader = new CoverArtLoader(HttpAudioDownloader::openConnection, CoverArtResizer::normalize, cache,
                cancellation, metrics::measure);
    }

    /** Returns the resized JPEG, or null when the picture is unavailable. */
    public byte[] load(String url) throws InterruptedException {
        return loader.load(NO_TRACK.withCoverArt(url, ""));
    }

    /** Stops a fetch in progress and deletes the cached pictures. */
    @Override public void close() throws IOException {
        loader.close();
        cache.close();
    }
}
