package com.audiopile.core.downloader;

import com.audiopile.core.image.CoverArtResizer;
/** The replaceable collaborators a downloader factory runs with: source lookup, HTTP, container preparation, image scaling. */
record DownloaderEngines(YouTubeAudioDownloader.IExtractor extractor, HttpAudioDownloader.IConnections connections,
                         YouTubeAudioDownloader.IContainerPreparer containers, CoverArtLoader.INormalizer images) {
    DownloaderEngines(YouTubeAudioDownloader.IExtractor extractor, HttpAudioDownloader.IConnections connections,
            YouTubeAudioDownloader.IContainerPreparer containers) {
        this(extractor, connections, containers, CoverArtResizer::normalize);
    }

    /** The production collaborators: NewPipe, plain HTTP, the pure-Java M4A repackager and the pure-Java image scaler. */
    static DownloaderEngines standard() {
        return new DownloaderEngines(new NewPipeClient(), HttpAudioDownloader::openConnection, M4aRepackager::prepare);
    }
}
