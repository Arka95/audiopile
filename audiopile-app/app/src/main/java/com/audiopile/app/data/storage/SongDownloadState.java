package com.audiopile.app.data.storage;

import android.content.Context;

import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CatalogStores;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Snapshots and compensates download attribution while one local song is deleted. */
final class SongDownloadState implements AutoCloseable {
    private final LibraryFiles files;
    private final CatalogStore catalog;
    private final LibraryPreferences preferences;
    private final String path;
    private final List<CatalogSong> songs = new ArrayList<>();
    private final Map<String, String> trackers = new LinkedHashMap<>();

    SongDownloadState(Context context, LibraryPreferences preferences, String path) throws IOException {
        this.preferences = preferences;
        this.path = path;
        files = new LibraryFiles(context, preferences.getLibraryRoot());
        catalog = CatalogStores.open(context, preferences.getLibraryRoot(), preferences.getBackend(), files);
        try {
            for (var playlist : catalog.playlists()) {
                for (CatalogSong song : catalog.songs(playlist.url())) {
                    if (SongDeletion.pathKey(song.localPath()).equals(SongDeletion.pathKey(path))) songs.add(song);
                }
            }
            for (String directory : List.of("data", "Music")) {
                var existing = files.readMetadata(directory, "downloaded.json");
                if (existing.isPresent()) trackers.put(directory, existing.get());
            }
        } catch (IOException | RuntimeException failure) {
            catalog.close();
            throw failure;
        }
    }

    void clear() throws StorageException {
        try {
            for (CatalogSong song : songs) catalog.putSong(song.withoutAudio());
            for (var tracker : trackers.entrySet()) {
                files.writeMetadata(tracker.getKey(), "downloaded.json",
                        PortableAudioIndex.withoutPath(tracker.getValue(), path));
            }
            export();
        } catch (IOException | SecurityException failure) {
            throw new StorageException("Unable to clear the song's download records.", failure);
        }
    }

    void restore() throws StorageException {
        IOException error = null;
        for (CatalogSong song : songs) {
            try { catalog.putSong(song); }
            catch (IOException failure) {
                if (error == null) error = failure; else error.addSuppressed(failure);
            }
        }
        for (var tracker : trackers.entrySet()) {
            try { files.writeMetadata(tracker.getKey(), "downloaded.json", tracker.getValue()); }
            catch (IOException failure) {
                if (error == null) error = failure; else error.addSuppressed(failure);
            }
        }
        try { export(); }
        catch (IOException failure) {
            if (error == null) error = failure; else error.addSuppressed(failure);
        }
        if (error != null) throw new StorageException("Unable to restore all download records.", error);
    }

    private void export() throws IOException {
        if (preferences.getBackend() == CatalogStores.Backend.SQLITE) CatalogStores.exportPortable(catalog, files);
    }

    @Override public void close() { catalog.close(); }
}
