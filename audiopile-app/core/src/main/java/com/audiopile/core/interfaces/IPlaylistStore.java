package com.audiopile.core.interfaces;

import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** Two-relation persistence contract shared by SQLite and portable CSV store adapters. */
public interface IPlaylistStore extends AutoCloseable {
    List<StoredPlaylist> playlists() throws IOException;
    StoredPlaylist playlist(String url) throws IOException;
    void putPlaylist(StoredPlaylist playlist) throws IOException;
    void deletePlaylist(String url) throws IOException;
    List<StoredTrack> tracks(String playlistUrl) throws IOException;
    void putTrack(StoredTrack track) throws IOException;
    void deleteTrack(String key) throws IOException;
    StoredTrack downloaded(ProviderTrack track) throws IOException;

    /** Replace one provider snapshot while retaining other playlists and compensating failed writes.
     * Persistent adapters override this boundary with their transaction or bulk-write mechanism.
     */
    default void replacePlaylist(StoredPlaylist playlist, List<StoredTrack> replacement) throws IOException {
        StoredPlaylist previous = playlist(playlist.url());
        List<StoredTrack> tracks = tracks(playlist.url());
        try {
            deletePlaylist(playlist.url());
            putPlaylist(playlist);
            for (StoredTrack track : replacement) putTrack(track);
        } catch (IOException | RuntimeException failure) {
            try {
                deletePlaylist(playlist.url());
                if (previous != null) {
                    putPlaylist(previous);
                    for (StoredTrack track : tracks) putTrack(track);
                }
            } catch (IOException | RuntimeException recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
    }

    default Map<String, Integer> trackCounts() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (StoredPlaylist playlist : playlists()) counts.put(playlist.url(), tracks(playlist.url()).size());
        return counts;
    }

    /** Whether this store already keeps the portable CSV files up to date, so no separate export is needed. */
    default boolean writesPortableFiles() { return false; }

    @Override
    void close();
}
