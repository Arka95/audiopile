package com.audiopile.app;

import android.app.Application;

import com.audiopile.app.data.storage.LibraryPreferences;
import com.audiopile.app.data.storage.PlaylistRepository;
import com.audiopile.app.importing.AmazonPlaylistImporter;
import com.audiopile.app.importing.AppleMusicLinks;
import com.audiopile.app.importing.AppleMusicPlaylistImporter;
import com.audiopile.app.importing.HttpPlaylistPageReader;
import com.audiopile.app.importing.PlaylistImporterRegistry;
import com.audiopile.app.importing.SpotifyLinks;
import com.audiopile.app.importing.SpotifyPlaylistImporter;

public final class AudiopileApplication extends Application implements androidx.work.Configuration.Provider {
    private PlaylistRepository playlistRepository;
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
        playlistImporters = new PlaylistImporterRegistry(java.util.List.of(
                new AmazonPlaylistImporter(this),
                new AppleMusicPlaylistImporter(new HttpPlaylistPageReader(AppleMusicLinks::redirect)),
                new SpotifyPlaylistImporter(new HttpPlaylistPageReader(SpotifyLinks::redirect))));
    }

    public PlaylistRepository getPlaylistRepository() {
        return playlistRepository;
    }

    public PlaylistImporterRegistry getPlaylistImporters() {
        return playlistImporters;
    }

    @Override
    public androidx.work.Configuration getWorkManagerConfiguration() {
        return new androidx.work.Configuration.Builder()
                .setExecutor(java.util.concurrent.Executors.newSingleThreadExecutor())
                .build();
    }
}
