package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

import java.io.IOException;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/** Two-relation persistence contract shared by SQLite and portable CSV catalog adapters. */
public interface CatalogStore extends AutoCloseable {
    List<CatalogPlaylist> playlists() throws IOException;
    CatalogPlaylist playlist(String url) throws IOException;
    void putPlaylist(CatalogPlaylist playlist) throws IOException;
    void deletePlaylist(String url) throws IOException;
    List<CatalogSong> songs(String playlistUrl) throws IOException;
    void putSong(CatalogSong song) throws IOException;
    void deleteSong(String key) throws IOException;
    CatalogSong downloaded(RemoteTrack track) throws IOException;

    /** Replace one provider snapshot while retaining other playlists and compensating failed writes.
     * Persistent adapters override this boundary with their transaction or bulk-write mechanism.
     */
    default void replacePlaylist(CatalogPlaylist playlist, List<CatalogSong> replacement) throws IOException {
        CatalogPlaylist previous = playlist(playlist.url());
        List<CatalogSong> songs = songs(playlist.url());
        try {
            deletePlaylist(playlist.url());
            putPlaylist(playlist);
            for (CatalogSong song : replacement) putSong(song);
        } catch (IOException | RuntimeException failure) {
            try {
                deletePlaylist(playlist.url());
                if (previous != null) {
                    putPlaylist(previous);
                    for (CatalogSong song : songs) putSong(song);
                }
            } catch (IOException | RuntimeException recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
    }

    default Map<String, Integer> songCounts() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (CatalogPlaylist playlist : playlists()) counts.put(playlist.url(), songs(playlist.url()).size());
        return counts;
    }

    @Override
    void close();
}
