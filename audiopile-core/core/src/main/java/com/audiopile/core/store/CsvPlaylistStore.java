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
/**
 * Portable store kept as two CSV files (playlists and tracks) in the library folder.
 *
 * <p>The whole store is held in memory, loaded once in the constructor, and each mutation rewrites the affected
 * file(s) in full through {@link ITextFiles}. Every mutation builds updated copies first, writes them, and only
 * then swaps the in-memory maps, so a failed write leaves memory unchanged; two-file changes restore the first
 * file if the second write fails. All methods are synchronized. The file names and column headers are
 * stored in existing libraries, so they are fixed.
 */
public final class CsvPlaylistStore implements IPlaylistStore {
    /** Saved name of the playlists file; unchanged so existing libraries keep working. */
    public static final String PLAYLIST_FILE = "amazonmusic.playlists.csv";
    /** Saved name of the tracks file; unchanged for the same compatibility reason. */
    public static final String TRACK_FILE = "all_songs.partial.csv";

    private final ITextFiles files;
    private final Map<String, StoredPlaylist> playlists = new LinkedHashMap<>();
    private final Map<String, StoredTrack> tracks = new LinkedHashMap<>();

    /**
     * Loads both files into memory. A track row with no song_key gets the default key
     * {@code hash(playlistUrl, songId, title):occurrence}, where occurrence counts repeats of the same identity so
     * duplicate rows stay distinct and stable across loads. A track whose playlist is not listed synthesizes one.
     *
     * @throws InvalidStoreException on malformed CSV, a blank playlist URL, or a track with no playlist or a duplicate key
     * @throws IOException if a file cannot be read
     */
    public CsvPlaylistStore(ITextFiles files) throws IOException {
        this.files = files;
        String playlistsText = files.read(PLAYLIST_FILE);
        String tracksText = files.read(TRACK_FILE);
        try {
            load(playlistsText, tracksText);
        } catch (IOException invalid) {
            throw new InvalidStoreException(invalid);
        }
    }

    /** Parses both file texts into the in-memory maps, failing with an {@link IOException} on the first invalid row. */
    private void load(String playlistsText, String tracksText) throws IOException {
        for (Map<String, String> row : CsvCodec.read(playlistsText, List.of("playlist_name", "playlist_url"))) {
            StoredPlaylist playlist = StoreColumns.playlist(row);
            if (playlist.url().isBlank()) {
                throw new IOException("CSV playlist URL is empty.");
            }
            playlists.put(playlist.url(), playlist);
        }
        Map<String, Integer> occurrences = new LinkedHashMap<>();
        for (Map<String, String> row : CsvCodec.read(tracksText, List.of("song_title", "playlist_url"))) {
            String identity = row.getOrDefault("playlist_url", "") + "\n"
                    + row.getOrDefault("song_id", "") + "\n" + row.getOrDefault("song_title", "");
            int occurrence = occurrences.merge(identity, 1, Integer::sum);
            StoredTrack track = StoreColumns.track(row, StableIds.hash(identity) + ":" + occurrence);
            if (track.playlistUrl().isBlank() || tracks.containsKey(track.key())) {
                throw new IOException("CSV track attribution is missing or duplicated.");
            }
            playlists.putIfAbsent(track.playlistUrl(), new StoredPlaylist(
                    track.playlistUrl(), row.getOrDefault("playlist_name", "Imported playlist"),
                    false, -1, 0));
            tracks.put(track.key(), track);
        }
    }

    @Override public synchronized List<StoredPlaylist> playlists() {
        return new ArrayList<>(playlists.values());
    }

    @Override public synchronized StoredPlaylist playlist(String url) {
        return playlists.get(url);
    }

    @Override public void putPlaylist(StoredPlaylist playlist) throws IOException {
        putPlaylists(List.of(playlist));
    }

    /** Writes the full playlists file once from a copy with these playlists added or replaced, then updates memory. */
    @Override public synchronized void putPlaylists(List<StoredPlaylist> changed) throws IOException {
        Map<String, StoredPlaylist> updated = new LinkedHashMap<>(playlists);
        for (StoredPlaylist playlist : changed) updated.put(playlist.url(), playlist);
        List<Map<String, String>> rows = new ArrayList<>();
        for (StoredPlaylist item : updated.values()) {
            rows.add(StoreColumns.row(item));
        }
        files.write(PLAYLIST_FILE, CsvCodec.write(StoreColumns.PLAYLISTS, rows));
        playlists.clear();
        playlists.putAll(updated);
    }

    /** Filters the in-memory tracks by playlist and sorts them by provider position. */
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

    /** Groups all in-memory tracks in one pass, then sorts each playlist's tracks by provider position. */
    @Override public synchronized Map<String, List<StoredTrack>> tracksByPlaylist() {
        Map<String, List<StoredTrack>> result = new LinkedHashMap<>();
        for (StoredTrack track : tracks.values()) {
            result.computeIfAbsent(track.playlistUrl(), url -> new ArrayList<>()).add(track);
        }
        for (List<StoredTrack> playlist : result.values()) {
            playlist.sort(Comparator.comparingInt(track -> track.track().position()));
        }
        return result;
    }

    /**
     * Removes one playlist and all its track occurrences while preserving other playlists. Writes the tracks file
     * first, then the playlists file; if the second write fails the previous track file is rewritten so the pair
     * stays consistent. A URL that is not stored is a no-op.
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

    /**
     * Persists one replacement snapshot with two bulk writes (tracks, then playlists) instead of rewriting per
     * track. A failed playlists write restores the previous track file before memory is advanced.
     *
     * @throws IOException if a replacement track belongs to another playlist or repeats a key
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

    /** Upserts one track by key and rewrites the tracks file; rejects tracks whose playlist is not stored. */
    @Override public synchronized void putTrack(StoredTrack track) throws IOException {
        putTracks(List.of(track));
    }

    /**
     * Upserts the tracks by key and rewrites the tracks file once for all of them. Memory changes only after
     * the write succeeds; a track whose playlist is not stored rejects the whole batch before any write.
     */
    @Override public synchronized void putTracks(List<StoredTrack> batch) throws IOException {
        if (batch.isEmpty()) return;
        Map<String, StoredTrack> updated = new LinkedHashMap<>(tracks);
        for (StoredTrack track : batch) {
            if (!playlists.containsKey(track.playlistUrl())) {
                throw new IOException("The track has no playlist store entry.");
            }
            updated.put(track.key(), track);
        }
        writeTracks(updated, playlists);
        tracks.clear();
        tracks.putAll(updated);
    }

    /** Scans memory for a downloaded occurrence with a local path whose track matches by identity or title and artist. */
    @Override public synchronized StoredTrack downloaded(ProviderTrack wanted) {
        for (StoredTrack stored : tracks.values()) {
            if (StoredTrack.DOWNLOADED.equals(stored.status()) && !stored.localPath().isBlank()
                    && stored.track().matches(wanted)) {
                return stored;
            }
        }
        return null;
    }

    /** Removes one track by key and rewrites the tracks file; an unknown key is a no-op with no write. */
    @Override public synchronized void deleteTrack(String key) throws IOException {
        if (!tracks.containsKey(key)) return;
        Map<String, StoredTrack> updated = new LinkedHashMap<>(tracks);
        updated.remove(key);
        writeTracks(updated, playlists);
        tracks.clear();
        tracks.putAll(updated);
    }

    /** Renders the tracks file from the given maps; each row carries its playlist's name (looked up in {@code updatedPlaylists}, empty if missing) for readers that see only this file. */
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

    @Override public void close() {}
}
