package com.audiopile.app;

import android.app.Application;

import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.LibraryAccess;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.RemotePlaylistRepository;
import com.audiopile.app.data.storage.LibraryFiles;
import com.audiopile.app.data.storage.PlaylistActions;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CsvCatalogStore;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.app.importing.HttpPlaylistPageReader;
import com.audiopile.app.importing.PlaylistImporterRegistry;
import com.audiopile.app.importing.PlaylistImport;
import com.audiopile.app.importing.audio.NewPipeDownloader;
import com.audiopile.app.importing.providers.amazon.AmazonPlaylistImporter;
import com.audiopile.app.importing.providers.apple.AppleMusicLinks;
import com.audiopile.app.importing.providers.apple.AppleMusicPlaylistImporter;
import com.audiopile.app.importing.providers.spotify.SpotifyLinks;
import com.audiopile.app.importing.providers.spotify.SpotifyPlaylistImporter;
import com.audiopile.app.importing.providers.youtube.YouTubePlaylistImporter;

public final class AudiopileApplication extends Application implements androidx.work.Configuration.Provider {
    private PlaylistRepository playlistRepository;
    private LibraryAccess libraryAccess;
    private RemotePlaylistRepository remotePlaylistRepository;
    private PlaylistImporterRegistry playlistImporters;
    private PlaylistActions playlistActions;
    private com.audiopile.app.ui.common.LocalArtworkLoader songArtwork;
    private com.audiopile.app.playback.PlaybackConnection playback;
    private com.audiopile.app.audio.eq.EqualizerController equalizer;
    private com.audiopile.app.recommendations.RecommendedAudio recommendedAudio;
    private final java.util.concurrent.locks.ReentrantLock libraryConfigurationLock =
            new java.util.concurrent.locks.ReentrantLock();

    public java.util.concurrent.locks.ReentrantLock getLibraryConfigurationLock() {
        return libraryConfigurationLock;
    }

    /** Union the phone catalog with the selected library's data folder before sync or after a root change.
     * Skipped while imports are unfinished, because workers write the same SQLite catalog.
     */
    public com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome refreshDriveCatalog()
            throws java.io.IOException {
        LibraryPreferences preferences = new LibraryPreferences(this);
        android.net.Uri root = preferences.getLibraryRoot();
        if (root == null) return com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome.NOT_APPLICABLE;
        boolean acquired;
        try {
            acquired = libraryConfigurationLock.tryLock(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new java.io.IOException("The drive catalog refresh was interrupted.", exception);
        }
        if (!acquired) return com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS;
        try {
            if (!ImportJobs.pendingSources(this).isEmpty()) {
                return com.audiopile.app.data.catalog.DriveCatalogRefresh.Outcome.SKIPPED_ACTIVE_IMPORTS;
            }
            return com.audiopile.app.data.catalog.DriveCatalogRefresh.refresh(this, root, preferences.getBackend());
        } finally {
            libraryConfigurationLock.unlock();
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        LibraryPreferences preferences = new LibraryPreferences(this);
        libraryAccess = new LibraryAccess(this, preferences, libraryConfigurationLock);
        playlistRepository = new PlaylistRepository(
                this, preferences, libraryConfigurationLock, this::refreshDriveCatalog);
        remotePlaylistRepository = new RemotePlaylistRepository(() -> {
            android.net.Uri root = preferences.getLibraryRoot();
            if (root == null) throw new java.io.IOException("Choose a library folder first.");
            return CatalogStores.open(this, root, preferences.getBackend(), new LibraryFiles(this, root));
        });
        playlistActions = new PlaylistActions(new PlaylistActions.Catalogs() {
            @Override public CatalogStore open() throws java.io.IOException {
                android.net.Uri root = preferences.getLibraryRoot();
                if (root == null) throw new java.io.IOException("Choose a library folder first.");
                return CatalogStores.open(AudiopileApplication.this, root, preferences.getBackend(),
                        new LibraryFiles(AudiopileApplication.this, root));
            }

            @Override public void export(CatalogStore store) throws java.io.IOException {
                if (!(store instanceof CsvCatalogStore)) {
                    CatalogStores.exportPortable(store,
                            new LibraryFiles(AudiopileApplication.this, preferences.getLibraryRoot()));
                }
            }
        }, new PlaylistActions.LocalFiles() {
            @Override public com.audiopile.app.data.model.PlaylistDocument rename(String uri, String name)
                    throws com.audiopile.app.data.storage.StorageException {
                return playlistRepository.renamePlaylist(uri, name);
            }

            @Override public void delete(String uri) throws com.audiopile.app.data.storage.StorageException {
                playlistRepository.deletePlaylist(uri);
            }

            @Override public void merge(String source, String target)
                    throws com.audiopile.app.data.storage.StorageException {
                playlistRepository.mergePlaylists(source, target);
            }
        }, new PlaylistActions.Jobs() {
            @Override public java.util.Set<String> activeSources() throws java.io.IOException {
                return ImportJobs.pendingSources(AudiopileApplication.this);
            }

            @Override public void sync(com.audiopile.app.importing.Playlist playlist) throws java.io.IOException {
                ImportJobs.syncAndWait(AudiopileApplication.this, playlist);
            }
        }, libraryConfigurationLock);
        playlistImporters = createPlaylistImporters((playlist, stop) -> {
            try (NewPipeDownloader.Group metadata = new NewPipeDownloader.Group(
                    new java.io.File(getCacheDir(), "audiopile-import"),
                    "playlist-metadata-" + java.util.UUID.randomUUID(), preferences.getAudioSettings(), stop)) {
                return metadata.readPlaylist(playlist, stop);
            }
        });
    }

    /** Compose provider adapters while allowing each worker to inject its owned metadata runtime.
     * URL-only UI validation shares the same registrations without starting extraction.
     */
    public PlaylistImporterRegistry createPlaylistImporters(PlaylistImport youtubeMetadata) {
        return new PlaylistImporterRegistry(java.util.List.of(
                new AmazonPlaylistImporter(this),
                new AppleMusicPlaylistImporter(new HttpPlaylistPageReader(AppleMusicLinks::redirect)),
                new SpotifyPlaylistImporter(new HttpPlaylistPageReader(SpotifyLinks::redirect)),
                new YouTubePlaylistImporter(youtubeMetadata)));
    }

    public PlaylistRepository getPlaylistRepository() {
        return playlistRepository;
    }

    /** Share one retained temporary-audio owner across recommendation screens and durable add jobs. */
    public synchronized com.audiopile.app.recommendations.RecommendedAudio getRecommendedAudio() {
        if (recommendedAudio == null) recommendedAudio =
                new com.audiopile.app.recommendations.RecommendedAudio(this, playlistRepository);
        return recommendedAudio;
    }

    public LibraryAccess getLibraryAccess() { return libraryAccess; }

    public PlaylistImporterRegistry getPlaylistImporters() {
        return playlistImporters;
    }

    public RemotePlaylistRepository getRemotePlaylistRepository() { return remotePlaylistRepository; }
    public PlaylistActions getPlaylistActions() { return playlistActions; }

    public synchronized com.audiopile.app.ui.common.LocalArtworkLoader getSongArtwork() {
        if (songArtwork == null) songArtwork = new com.audiopile.app.ui.common.LocalArtworkLoader(
                this, playlistRepository, new LibraryPreferences(this));
        return songArtwork;
    }

    public synchronized com.audiopile.app.playback.PlaybackConnection getPlayback() {
        if (playback == null) playback = new com.audiopile.app.playback.PlaybackConnection(this);
        return playback;
    }

    /** Lazily create the process-wide equalizer; must first be called on the main thread. */
    public synchronized com.audiopile.app.audio.eq.EqualizerController getEqualizer() {
        if (equalizer == null) equalizer = new com.audiopile.app.audio.eq.EqualizerController(this);
        return equalizer;
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (songArtwork != null) songArtwork.trimMemory();
    }

    @Override
    public androidx.work.Configuration getWorkManagerConfiguration() {
        return new androidx.work.Configuration.Builder()
                .setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
                .build();
    }
}
