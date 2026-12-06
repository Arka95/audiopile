package com.audiopile.app.data.storage;

import android.content.Context;

import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.catalog.CsvCatalogStore;
import com.audiopile.app.data.catalog.DriveCatalogRefresh;
import com.audiopile.app.data.catalog.SongBlacklist;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.audio.AudioMetadata;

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
    private final CsvCatalogStore.Files csvFiles;
    private final String previousBlacklist;
    private final SongBlacklist blacklist;
    private final boolean blacklistDeletedSong;

    SongDownloadState(Context context, LibraryPreferences preferences, String path, boolean blacklistDeletedSong)
            throws IOException {
        this.preferences = preferences;
        this.path = path;
        this.blacklistDeletedSong = blacklistDeletedSong;
        files = new LibraryFiles(context, preferences.getLibraryRoot());
        if (DriveCatalogRefresh.refresh(context, preferences.getLibraryRoot(), preferences.getBackend())
                == DriveCatalogRefresh.Outcome.INVALID_DRIVE_CATALOG) {
            throw new IOException("Repair the library CSV files before deleting songs.");
        }
        csvFiles = files.csvFiles();
        previousBlacklist = csvFiles.read(SongBlacklist.FILE);
        blacklist = new SongBlacklist(previousBlacklist);
        catalog = CatalogStores.open(context, preferences.getLibraryRoot(), preferences.getBackend(), files);
        try {
            List<CatalogSong> allSongs = new ArrayList<>();
            List<RemoteTrack> identities = new ArrayList<>();
            for (var playlist : catalog.playlists()) {
                for (CatalogSong song : catalog.songs(playlist.url())) {
                    allSongs.add(song);
                    if (SongDeletion.pathKey(song.localPath()).equals(SongDeletion.pathKey(path))) {
                        songs.add(song);
                        identities.add(song.track());
                    }
                }
            }
            for (String directory : List.of("data", "Music")) {
                var existing = files.readMetadata(directory, "downloaded.json");
                if (existing.isPresent()) {
                    trackers.put(directory, existing.get());
                    identities.addAll(PortableAudioIndex.tracksAtPath(existing.get(), path));
                }
            }
            if (blacklistDeletedSong) {
                identities.removeIf(track -> track.songId().isBlank() && track.title().isBlank());
                if (identities.isEmpty()) {
                    try (var input = files.openAudio(path)) {
                        AudioMetadata.Tags tags = AudioMetadata.read(input, path);
                        String title = tags.title().isBlank()
                                ? com.audiopile.app.data.model.PlaylistEntry.fromPath(path).getTitle() : tags.title();
                        identities.add(new RemoteTrack(tags.songId(), title, tags.artist(), tags.album(), 0, -1, ""));
                    }
                }
                for (RemoteTrack track : identities) blacklist.add(track);
                for (CatalogSong song : allSongs) {
                    if (!songs.contains(song) && blacklist.contains(song.track())) {
                        songs.add(song);
                    }
                }
            }
        } catch (IOException | RuntimeException failure) {
            catalog.close();
            throw failure;
        }
    }

    void clear() throws StorageException {
        try {
            if (blacklistDeletedSong) csvFiles.write(SongBlacklist.FILE, blacklist.text());
            for (CatalogSong song : songs) catalog.deleteSong(song.key());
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
        if (blacklistDeletedSong) {
            try { csvFiles.write(SongBlacklist.FILE, previousBlacklist); }
            catch (IOException failure) { error = failure; }
        }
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
