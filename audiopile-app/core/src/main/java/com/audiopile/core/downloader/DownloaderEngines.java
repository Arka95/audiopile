package com.audiopile.core.downloader;

import com.audiopile.core.image.CoverArtResizer;
/**
 * The replaceable collaborators a downloader factory runs with: source lookup, HTTP, container preparation, image scaling.
 * Bundling them in one record lets tests substitute any engine without touching the network, and keeps the
 * production wiring in a single place ({@link #standard()}).
 */
record DownloaderEngines(YouTubeAudioDownloader.IExtractor extractor, HttpAudioDownloader.IConnections connections,
                         YouTubeAudioDownloader.IContainerPreparer containers, CoverArtLoader.INormalizer images) {
    /** Build the engines with the default CoverArt normalizer ({@code CoverArtResizer::normalize}); tests override only what they fake. */
    DownloaderEngines(YouTubeAudioDownloader.IExtractor extractor, HttpAudioDownloader.IConnections connections,
            YouTubeAudioDownloader.IContainerPreparer containers) {
        this(extractor, connections, containers, CoverArtResizer::normalize);
    }

    /** The production collaborators: NewPipe, plain HTTP, the pure-Java M4A repackager and the pure-Java image scaler. */
    static DownloaderEngines standard() {
        return new DownloaderEngines(new NewPipeClient(), HttpAudioDownloader::openConnection, M4aRepackager::prepare);
    }
}
