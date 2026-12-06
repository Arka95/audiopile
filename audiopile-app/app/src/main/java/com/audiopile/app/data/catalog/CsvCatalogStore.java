package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.ImportIds;
import com.audiopile.app.importing.RemoteTrack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** CSV implementation of the same playlist/song relations used by SQLite. */
public final class CsvCatalogStore implements CatalogStore {
    public static final String PLAYLIST_FILE = "amazonmusic.playlists.csv";
    public static final String SONG_FILE = "all_songs.partial.csv";

    public interface Files {
        String read(String name) throws IOException;
        void write(String name, String text) throws IOException;
    }

    private final Files files;
    private final Map<String, CatalogPlaylist> playlists = new LinkedHashMap<>();
    private final Map<String, CatalogSong> songs = new LinkedHashMap<>();

    public CsvCatalogStore(Files files) throws IOException {
        this.files = files;
        for (Map<String, String> row : CsvCodec.read(
                files.read(PLAYLIST_FILE), List.of("playlist_name", "playlist_url"))) {
            CatalogPlaylist playlist = CatalogColumns.playlist(row);
            if (playlist.url().isBlank()) {
                throw new IOException("CSV playlist URL is empty.");
            }
            playlists.put(playlist.url(), playlist);
        }
        Map<String, Integer> occurrences = new LinkedHashMap<>();
        for (Map<String, String> row : CsvCodec.read(
                files.read(SONG_FILE), List.of("song_title", "playlist_url"))) {
            String identity = row.getOrDefault("playlist_url", "") + "\n"
                    + row.getOrDefault("song_id", "") + "\n" + row.getOrDefault("song_title", "");
            int occurrence = occurrences.merge(identity, 1, Integer::sum);
            CatalogSong song = CatalogColumns.song(row, ImportIds.hash(identity) + ":" + occurrence);
            if (song.playlistUrl().isBlank() || songs.containsKey(song.key())) {
                throw new IOException("CSV song attribution is missing or duplicated.");
            }
            playlists.putIfAbsent(song.playlistUrl(), new CatalogPlaylist(
                    song.playlistUrl(), row.getOrDefault("playlist_name", "Imported playlist"),
                    "", false, -1, 0));
            songs.put(song.key(), song);
        }
    }

    @Override public synchronized List<CatalogPlaylist> playlists() {
        return new ArrayList<>(playlists.values());
    }

    @Override public synchronized CatalogPlaylist playlist(String url) {
        return playlists.get(url);
    }

    @Override public synchronized void putPlaylist(CatalogPlaylist playlist) throws IOException {
        Map<String, CatalogPlaylist> updated = new LinkedHashMap<>(playlists);
        updated.put(playlist.url(), playlist);
        List<Map<String, String>> rows = new ArrayList<>();
        for (CatalogPlaylist item : updated.values()) {
            rows.add(CatalogColumns.row(item));
        }
        files.write(PLAYLIST_FILE, CsvCodec.write(CatalogColumns.PLAYLISTS, rows));
        playlists.clear();
        playlists.putAll(updated);
    }

    @Override public synchronized List<CatalogSong> songs(String playlistUrl) {
        List<CatalogSong> result = new ArrayList<>();
        for (CatalogSong song : songs.values()) {
            if (song.playlistUrl().equals(playlistUrl)) {
                result.add(song);
            }
        }
        result.sort(Comparator.comparingInt(song -> song.track().position()));
        return result;
    }

    /** Remove one source and all its occurrences while preserving other playlists.
     * Restore song rows if the second portable-file write fails.
     */
    @Override public synchronized void deletePlaylist(String url) throws IOException {
        if (!playlists.containsKey(url)) return;
        Map<String, CatalogPlaylist> updatedPlaylists = new LinkedHashMap<>(playlists);
        Map<String, CatalogSong> updatedSongs = new LinkedHashMap<>(songs);
        updatedPlaylists.remove(url);
        updatedSongs.values().removeIf(song -> song.playlistUrl().equals(url));
        writeSongs(updatedSongs, updatedPlaylists);
        try {
            List<Map<String, String>> rows = new ArrayList<>();
            for (CatalogPlaylist playlist : updatedPlaylists.values()) rows.add(CatalogColumns.row(playlist));
            files.write(PLAYLIST_FILE, CsvCodec.write(CatalogColumns.PLAYLISTS, rows));
        } catch (IOException | RuntimeException exception) {
            try {
                writeSongs(songs, playlists);
            } catch (IOException | RuntimeException recovery) {
                exception.addSuppressed(recovery);
            }
            throw exception;
        }
        playlists.clear();
        playlists.putAll(updatedPlaylists);
        songs.clear();
        songs.putAll(updatedSongs);
    }

    /** Persist one replacement snapshot with two bulk writes instead of rewriting per song.
     * Failed metadata writes restore the previous song file before advancing in-memory state.
     */
    @Override public synchronized void replacePlaylist(CatalogPlaylist playlist, List<CatalogSong> replacement)
            throws IOException {
        Map<String, CatalogPlaylist> updatedPlaylists = new LinkedHashMap<>(playlists);
        Map<String, CatalogSong> updatedSongs = new LinkedHashMap<>(songs);
        updatedPlaylists.put(playlist.url(), playlist);
        updatedSongs.values().removeIf(song -> song.playlistUrl().equals(playlist.url()));
        for (CatalogSong song : replacement) {
            if (!song.playlistUrl().equals(playlist.url())
                    || updatedSongs.putIfAbsent(song.key(), song) != null) {
                throw new IOException("Invalid replacement song attribution or duplicate identity.");
            }
        }
        writeSongs(updatedSongs, updatedPlaylists);
        try {
            List<Map<String, String>> rows = new ArrayList<>();
            for (CatalogPlaylist item : updatedPlaylists.values()) rows.add(CatalogColumns.row(item));
            files.write(PLAYLIST_FILE, CsvCodec.write(CatalogColumns.PLAYLISTS, rows));
        } catch (IOException | RuntimeException failure) {
            try {
                writeSongs(songs, playlists);
            } catch (IOException | RuntimeException recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
        playlists.clear();
        playlists.putAll(updatedPlaylists);
        songs.clear();
        songs.putAll(updatedSongs);
    }

    @Override public synchronized Map<String, Integer> songCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (CatalogSong song : songs.values()) counts.merge(song.playlistUrl(), 1, Integer::sum);
        return counts;
    }

    @Override public synchronized void putSong(CatalogSong song) throws IOException {
        if (!playlists.containsKey(song.playlistUrl())) {
            throw new IOException("The song has no playlist catalog entry.");
        }
        Map<String, CatalogSong> updated = new LinkedHashMap<>(songs);
        updated.put(song.key(), song);
        writeSongs(updated, playlists);
        songs.clear();
        songs.putAll(updated);
    }

    @Override public synchronized CatalogSong downloaded(RemoteTrack track) {
        for (CatalogSong song : songs.values()) {
            if (CatalogSong.DOWNLOADED.equals(song.status()) && !song.localPath().isBlank()
                    && song.track().matches(track)) {
                return song;
            }
        }
        return null;
    }

    @Override public synchronized void deleteSong(String key) throws IOException {
        if (!songs.containsKey(key)) return;
        Map<String, CatalogSong> updated = new LinkedHashMap<>(songs);
        updated.remove(key);
        writeSongs(updated, playlists);
        songs.clear();
        songs.putAll(updated);
    }

    /** Copy a complete catalog into the portable two-file representation.
     * SQLite jobs use this export at finalization so desktop tools can read the metadata.
     */
    public synchronized void copyFrom(CatalogStore source) throws IOException {
        Map<String, CatalogPlaylist> updatedPlaylists = new LinkedHashMap<>();
        Map<String, CatalogSong> updatedSongs = new LinkedHashMap<>();
        for (CatalogPlaylist playlist : source.playlists()) {
            updatedPlaylists.put(playlist.url(), playlist);
            for (CatalogSong song : source.songs(playlist.url())) {
                updatedSongs.put(song.key(), song);
            }
        }
        List<Map<String, String>> rows = new ArrayList<>();
        for (CatalogPlaylist playlist : updatedPlaylists.values()) {
            rows.add(CatalogColumns.row(playlist));
        }
        files.write(PLAYLIST_FILE, CsvCodec.write(CatalogColumns.PLAYLISTS, rows));
        writeSongs(updatedSongs, updatedPlaylists);
        playlists.clear();
        playlists.putAll(updatedPlaylists);
        songs.clear();
        songs.putAll(updatedSongs);
    }

    private void writeSongs(
            Map<String, CatalogSong> updatedSongs, Map<String, CatalogPlaylist> updatedPlaylists)
            throws IOException {
        List<Map<String, String>> rows = new ArrayList<>();
        for (CatalogSong song : updatedSongs.values()) {
            CatalogPlaylist playlist = updatedPlaylists.get(song.playlistUrl());
            rows.add(CatalogColumns.row(song, playlist == null ? "" : playlist.name()));
        }
        files.write(SONG_FILE, CsvCodec.write(CatalogColumns.SONGS, rows));
    }

    @Override public void close() {}
}
