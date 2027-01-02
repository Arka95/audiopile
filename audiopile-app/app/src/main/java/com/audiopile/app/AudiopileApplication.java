package com.audiopile.app;

import android.app.Application;

import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.LibraryAccess;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.data.storage.RemotePlaylistRepository;
import com.audiopile.app.data.storage.StoreFilesVersion;
import com.audiopile.app.data.storage.PlaylistActions;
import com.audiopile.app.host.AndroidPlaylistStores;
import com.audiopile.app.jobs.ImportJobs;
import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.PlaylistImporterRegistry;

public final class AudiopileApplication extends Application implements androidx.work.Configuration.Provider {
    private PlaylistRepository playlistRepository;
    private LibraryAccess libraryAccess;
    private RemotePlaylistRepository remotePlaylistRepository;
    private PlaylistImporterRegistry playlistImporters;
    private PlaylistActions playlistActions;
    private com.audiopile.app.ui.common.LocalCoverArtLoader trackCoverArt;
    private com.audiopile.app.playback.PlaybackConnection playback;
    private com.audiopile.app.audio.eq.EqualizerController equalizer;
    private com.audiopile.app.recommendations.RecommendedAudio recommendedAudio;
    private final java.util.concurrent.locks.ReentrantLock libraryConfigurationLock =
            new java.util.concurrent.locks.ReentrantLock();

    public java.util.concurrent.locks.ReentrantLock getLibraryConfigurationLock() {
        return libraryConfigurationLock;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        LibraryPreferences preferences = new LibraryPreferences(this);
        libraryAccess = new LibraryAccess(this, preferences, libraryConfigurationLock);
        playlistRepository = new PlaylistRepository(this, preferences, libraryConfigurationLock);
        PlaylistActions.IStores stores = () -> {
            android.net.Uri root = preferences.getLibraryRoot();
            if (root == null) throw new java.io.IOException("Choose a library folder first.");
            return AndroidPlaylistStores.open(this, root);
        };
        remotePlaylistRepository = new RemotePlaylistRepository(new RemotePlaylistRepository.IStoreFactory() {
            @Override public com.audiopile.core.interfaces.IPlaylistStore open() throws java.io.IOException {
                return stores.open();
            }

            @Override public String version() throws java.io.IOException {
                android.net.Uri root = preferences.getLibraryRoot();
                return root == null ? "" : StoreFilesVersion.read(AudiopileApplication.this, root);
            }
        });
        playlistActions = new PlaylistActions(stores, new PlaylistActions.ILocalFiles() {
            @Override public com.audiopile.core.model.PlaylistDocument rename(String uri, String name)
                    throws com.audiopile.app.data.storage.StorageException {
                return playlistRepository.renamePlaylist(uri, name);
            }

            @Override public com.audiopile.core.model.PlaylistDocument load(String uri)
                    throws com.audiopile.app.data.storage.StorageException {
                return playlistRepository.loadPlaylist(uri);
            }

            @Override public void delete(String uri) throws com.audiopile.app.data.storage.StorageException {
                playlistRepository.deletePlaylist(uri);
            }

            @Override public void save(com.audiopile.core.model.PlaylistDocument playlist,
                    java.util.List<com.audiopile.core.model.PlaylistEntry> entries)
                    throws com.audiopile.app.data.storage.StorageException {
                playlistRepository.savePlaylist(playlist, entries);
            }

            @Override public void delete(com.audiopile.core.model.PlaylistDocument playlist)
                    throws com.audiopile.app.data.storage.StorageException {
                playlistRepository.deletePlaylist(playlist);
            }
        }, new PlaylistActions.IJobs() {
            @Override public java.util.Set<String> activeSources() throws java.io.IOException {
                return ImportJobs.pendingSources(AudiopileApplication.this);
            }

            @Override public void sync(com.audiopile.core.model.PlaylistLink playlist) throws java.io.IOException {
                ImportJobs.syncAndWait(AudiopileApplication.this, playlist);
            }
        }, libraryConfigurationLock);
        playlistImporters = PlaylistImportJob.linkRegistry();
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

    public synchronized com.audiopile.app.ui.common.LocalCoverArtLoader getTrackCoverArt() {
        if (trackCoverArt == null) trackCoverArt = new com.audiopile.app.ui.common.LocalCoverArtLoader(
                this, playlistRepository, new LibraryPreferences(this));
        return trackCoverArt;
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
        if (trackCoverArt != null) trackCoverArt.trimMemory();
    }

    @Override
    public androidx.work.Configuration getWorkManagerConfiguration() {
        return new androidx.work.Configuration.Builder()
                .setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
                .build();
    }
}
