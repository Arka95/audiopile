package com.audiopile.core.store;

import com.audiopile.core.model.StableIds;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** CSV implementation of the same playlist/track relations used by SQLite. */
public final class CsvPlaylistStore implements IPlaylistStore {
    public static final String PLAYLIST_FILE = "amazonmusic.playlists.csv";
    public static final String TRACK_FILE = "all_songs.partial.csv";

    private final ITextFiles files;
    private final Map<String, StoredPlaylist> playlists = new LinkedHashMap<>();
    private final Map<String, StoredTrack> tracks = new LinkedHashMap<>();

    public CsvPlaylistStore(ITextFiles files) throws IOException {
        this.files = files;
        for (Map<String, String> row : CsvCodec.read(
                files.read(PLAYLIST_FILE), List.of("playlist_name", "playlist_url"))) {
            StoredPlaylist playlist = StoreColumns.playlist(row);
            if (playlist.url().isBlank()) {
                throw new IOException("CSV playlist URL is empty.");
            }
            playlists.put(playlist.url(), playlist);
        }
        Map<String, Integer> occurrences = new LinkedHashMap<>();
        for (Map<String, String> row : CsvCodec.read(
                files.read(TRACK_FILE), List.of("song_title", "playlist_url"))) {
            String identity = row.getOrDefault("playlist_url", "") + "\n"
                    + row.getOrDefault("song_id", "") + "\n" + row.getOrDefault("song_title", "");
            int occurrence = occurrences.merge(identity, 1, Integer::sum);
            StoredTrack track = StoreColumns.track(row, StableIds.hash(identity) + ":" + occurrence);
            if (track.playlistUrl().isBlank() || tracks.containsKey(track.key())) {
                throw new IOException("CSV track attribution is missing or duplicated.");
            }
            playlists.putIfAbsent(track.playlistUrl(), new StoredPlaylist(
                    track.playlistUrl(), row.getOrDefault("playlist_name", "Imported playlist"),
                    "", false, -1, 0));
            tracks.put(track.key(), track);
        }
    }

    @Override public synchronized List<StoredPlaylist> playlists() {
        return new ArrayList<>(playlists.values());
    }

    @Override public synchronized StoredPlaylist playlist(String url) {
        return playlists.get(url);
    }

    @Override public synchronized void putPlaylist(StoredPlaylist playlist) throws IOException {
        Map<String, StoredPlaylist> updated = new LinkedHashMap<>(playlists);
        updated.put(playlist.url(), playlist);
        List<Map<String, String>> rows = new ArrayList<>();
        for (StoredPlaylist item : updated.values()) {
            rows.add(StoreColumns.row(item));
        }
        files.write(PLAYLIST_FILE, CsvCodec.write(StoreColumns.PLAYLISTS, rows));
        playlists.clear();
        playlists.putAll(updated);
    }

    @Override public synchronized List<StoredTrack> tracks(String playlistUrl) {
        List<StoredTrack> result = new ArrayList<>();
        for (StoredTrack track : tracks.values()) {
            if (track.playlistUrl().equals(playlistUrl)) {
                result.add(track);
            }
        }
        result.sort(Comparator.comparingInt(track -> track.track().position()));
        return result;
    }

    /** Remove one source and all its occurrences while preserving other playlists.
     * Restore track rows if the second portable-file write fails.
     */
    @Override public synchronized void deletePlaylist(String url) throws IOException {
        if (!playlists.containsKey(url)) return;
        Map<String, StoredPlaylist> updatedPlaylists = new LinkedHashMap<>(playlists);
        Map<String, StoredTrack> updatedTracks = new LinkedHashMap<>(tracks);
        updatedPlaylists.remove(url);
        updatedTracks.values().removeIf(track -> track.playlistUrl().equals(url));
        writeTracks(updatedTracks, updatedPlaylists);
        try {
            List<Map<String, String>> rows = new ArrayList<>();
            for (StoredPlaylist playlist : updatedPlaylists.values()) rows.add(StoreColumns.row(playlist));
            files.write(PLAYLIST_FILE, CsvCodec.write(StoreColumns.PLAYLISTS, rows));
        } catch (IOException | RuntimeException exception) {
            try {
                writeTracks(tracks, playlists);
            } catch (IOException | RuntimeException recovery) {
                exception.addSuppressed(recovery);
            }
            throw exception;
        }
        playlists.clear();
        playlists.putAll(updatedPlaylists);
        tracks.clear();
        tracks.putAll(updatedTracks);
    }

    /** Persist one replacement snapshot with two bulk writes instead of rewriting per track.
     * Failed metadata writes restore the previous track file before advancing in-memory state.
     */
    @Override public synchronized void replacePlaylist(StoredPlaylist playlist, List<StoredTrack> replacement)
            throws IOException {
        Map<String, StoredPlaylist> updatedPlaylists = new LinkedHashMap<>(playlists);
        Map<String, StoredTrack> updatedTracks = new LinkedHashMap<>(tracks);
        updatedPlaylists.put(playlist.url(), playlist);
        updatedTracks.values().removeIf(track -> track.playlistUrl().equals(playlist.url()));
        for (StoredTrack track : replacement) {
            if (!track.playlistUrl().equals(playlist.url())
                    || updatedTracks.putIfAbsent(track.key(), track) != null) {
                throw new IOException("Invalid replacement track attribution or duplicate identity.");
            }
        }
        writeTracks(updatedTracks, updatedPlaylists);
        try {
            List<Map<String, String>> rows = new ArrayList<>();
            for (StoredPlaylist item : updatedPlaylists.values()) rows.add(StoreColumns.row(item));
            files.write(PLAYLIST_FILE, CsvCodec.write(StoreColumns.PLAYLISTS, rows));
        } catch (IOException | RuntimeException failure) {
            try {
                writeTracks(tracks, playlists);
            } catch (IOException | RuntimeException recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
        playlists.clear();
        playlists.putAll(updatedPlaylists);
        tracks.clear();
        tracks.putAll(updatedTracks);
    }

    @Override public synchronized Map<String, Integer> trackCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (StoredTrack track : tracks.values()) counts.merge(track.playlistUrl(), 1, Integer::sum);
        return counts;
    }

    @Override public synchronized void putTrack(StoredTrack track) throws IOException {
        if (!playlists.containsKey(track.playlistUrl())) {
            throw new IOException("The track has no playlist store entry.");
        }
        Map<String, StoredTrack> updated = new LinkedHashMap<>(tracks);
        updated.put(track.key(), track);
        writeTracks(updated, playlists);
        tracks.clear();
        tracks.putAll(updated);
    }

    @Override public synchronized StoredTrack downloaded(ProviderTrack wanted) {
        for (StoredTrack stored : tracks.values()) {
            if (StoredTrack.DOWNLOADED.equals(stored.status()) && !stored.localPath().isBlank()
                    && stored.track().matches(wanted)) {
                return stored;
            }
        }
        return null;
    }

    @Override public synchronized void deleteTrack(String key) throws IOException {
        if (!tracks.containsKey(key)) return;
        Map<String, StoredTrack> updated = new LinkedHashMap<>(tracks);
        updated.remove(key);
        writeTracks(updated, playlists);
        tracks.clear();
        tracks.putAll(updated);
    }

    /** Copy a complete store into the portable two-file representation.
     * SQLite jobs use this export at finalization so desktop tools can read the metadata.
     */
    public synchronized void copyFrom(IPlaylistStore source) throws IOException {
        Map<String, StoredPlaylist> updatedPlaylists = new LinkedHashMap<>();
        Map<String, StoredTrack> updatedTracks = new LinkedHashMap<>();
        for (StoredPlaylist playlist : source.playlists()) {
            updatedPlaylists.put(playlist.url(), playlist);
            for (StoredTrack track : source.tracks(playlist.url())) {
                updatedTracks.put(track.key(), track);
            }
        }
        List<Map<String, String>> rows = new ArrayList<>();
        for (StoredPlaylist playlist : updatedPlaylists.values()) {
            rows.add(StoreColumns.row(playlist));
        }
        String previousPlaylists = files.read(PLAYLIST_FILE);
        files.write(PLAYLIST_FILE, CsvCodec.write(StoreColumns.PLAYLISTS, rows));
        try {
            writeTracks(updatedTracks, updatedPlaylists);
        } catch (IOException | RuntimeException failure) {
            try {
                files.write(PLAYLIST_FILE, previousPlaylists);
            } catch (IOException restoreFailure) {
                failure.addSuppressed(restoreFailure);
            }
            throw failure;
        }
        playlists.clear();
        playlists.putAll(updatedPlaylists);
        tracks.clear();
        tracks.putAll(updatedTracks);
    }

    private void writeTracks(
            Map<String, StoredTrack> updatedTracks, Map<String, StoredPlaylist> updatedPlaylists)
            throws IOException {
        List<Map<String, String>> rows = new ArrayList<>();
        for (StoredTrack track : updatedTracks.values()) {
            StoredPlaylist playlist = updatedPlaylists.get(track.playlistUrl());
            rows.add(StoreColumns.row(track, playlist == null ? "" : playlist.name()));
        }
        files.write(TRACK_FILE, CsvCodec.write(StoreColumns.TRACKS, rows));
    }

    @Override public boolean writesPortableFiles() { return true; }

    @Override public void close() {}
}
