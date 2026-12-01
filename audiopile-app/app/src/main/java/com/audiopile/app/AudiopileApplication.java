package com.audiopile.app;

import android.app.Application;

import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.RemotePlaylistRepository;
import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.importing.HttpPlaylistPageReader;
import com.audiopile.app.importing.PlaylistImporterRegistry;
import com.audiopile.app.importing.PlaylistPageReader;
import com.audiopile.app.importing.YtDlpDownloader;
import com.audiopile.app.importing.providers.amazon.AmazonPlaylistImporter;
import com.audiopile.app.importing.providers.apple.AppleMusicLinks;
import com.audiopile.app.importing.providers.apple.AppleMusicPlaylistImporter;
import com.audiopile.app.importing.providers.spotify.SpotifyLinks;
import com.audiopile.app.importing.providers.spotify.SpotifyPlaylistImporter;
import com.audiopile.app.importing.providers.youtube.YouTubePlaylistImporter;

public final class AudiopileApplication extends Application implements androidx.work.Configuration.Provider {
    private PlaylistRepository playlistRepository;
    private RemotePlaylistRepository remotePlaylistRepository;
    private PlaylistImporterRegistry playlistImporters;
    private final java.util.concurrent.locks.ReentrantLock libraryConfigurationLock =
            new java.util.concurrent.locks.ReentrantLock();

    public java.util.concurrent.locks.ReentrantLock getLibraryConfigurationLock() {
        return libraryConfigurationLock;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        LibraryPreferences preferences = new LibraryPreferences(this);
        playlistRepository = new PlaylistRepository(this, preferences);
        remotePlaylistRepository = new RemotePlaylistRepository(() -> {
            android.net.Uri root = preferences.getLibraryRoot();
            if (root == null) throw new java.io.IOException("Choose a library folder first.");
            return CatalogStores.open(this, root, preferences.getBackend(), new LibraryFiles(this, root));
        });
        playlistImporters = createPlaylistImporters((url, stop) -> {
            try (YtDlpDownloader metadata = new YtDlpDownloader(this,
                    "playlist-metadata-" + java.util.UUID.randomUUID(), stop, ignored -> {})) {
                return metadata.readPlaylist(url);
            }
        });
    }

    /** Compose provider adapters while allowing each worker to inject its owned metadata runtime.
     * URL-only UI validation shares the same registrations without starting extraction.
     */
    public PlaylistImporterRegistry createPlaylistImporters(PlaylistPageReader youtubeMetadata) {
        return new PlaylistImporterRegistry(java.util.List.of(
                new AmazonPlaylistImporter(this),
                new AppleMusicPlaylistImporter(new HttpPlaylistPageReader(AppleMusicLinks::redirect)),
                new SpotifyPlaylistImporter(new HttpPlaylistPageReader(SpotifyLinks::redirect)),
                new YouTubePlaylistImporter(youtubeMetadata)));
    }

    public PlaylistRepository getPlaylistRepository() {
        return playlistRepository;
    }

    public PlaylistImporterRegistry getPlaylistImporters() {
        return playlistImporters;
    }

    public RemotePlaylistRepository getRemotePlaylistRepository() { return remotePlaylistRepository; }

    @Override
    public androidx.work.Configuration getWorkManagerConfiguration() {
        return new androidx.work.Configuration.Builder()
                .setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
                .build();
    }
}
