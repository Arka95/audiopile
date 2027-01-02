package com.audiopile.core.interfaces;

import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * Two-relation persistence contract for the playlist Store, kept as portable CSV files.
 *
 * <p>The two relations are playlists (keyed by source URL) and tracks (one row per track occurrence, keyed by
 * {@code StoredTrack.key()} and attributed to a playlist URL). Implemented in core by
 * {@link com.audiopile.core.store.CsvPlaylistStore}. Methods block on file I/O and report failures as
 * {@link IOException}; the implementation in core is synchronized per instance, so callers may share one store
 * across import threads. Not for UI threads.
 */
public interface IPlaylistStore extends AutoCloseable {
    /** Returns all playlists in a stable order; the list is a copy the caller may modify. */
    List<StoredPlaylist> playlists() throws IOException;

    /** Returns the playlist with this source URL, or {@code null} when it is not stored. */
    StoredPlaylist playlist(String url) throws IOException;

    /** Inserts the playlist or replaces the stored one with the same URL; its tracks are not touched. */
    void putPlaylist(StoredPlaylist playlist) throws IOException;

    /**
     * Inserts or replaces several playlists by URL. Persistent adapters override this with a single file write;
     * this default calls {@link #putPlaylist} for each in order and stops at the first failure.
     */
    default void putPlaylists(List<StoredPlaylist> playlists) throws IOException {
        for (StoredPlaylist playlist : playlists) putPlaylist(playlist);
    }

    /** Removes the playlist and all its tracks; a URL that is not stored is not an error. */
    void deletePlaylist(String url) throws IOException;

    /** Returns the playlist's track occurrences ordered by playlist position; empty when the playlist has none. */
    List<StoredTrack> tracks(String playlistUrl) throws IOException;

    /**
     * Returns the track occurrences of every playlist by source URL, each list ordered by playlist position.
     * Playlists without tracks are left out. This default reads one playlist at a time; stores that hold all
     * rows override it with a single pass.
     */
    default Map<String, List<StoredTrack>> tracksByPlaylist() throws IOException {
        Map<String, List<StoredTrack>> result = new LinkedHashMap<>();
        for (StoredPlaylist playlist : playlists()) {
            List<StoredTrack> tracks = tracks(playlist.url());
            if (!tracks.isEmpty()) result.put(playlist.url(), tracks);
        }
        return result;
    }

    /**
     * Inserts the track occurrence or replaces the one with the same key.
     *
     * @throws IOException if the track's playlist is not stored or the write fails
     */
    void putTrack(StoredTrack track) throws IOException;

    /**
     * Inserts or replaces several track occurrences by key as one write. Persistent adapters override this
     * with a single file write; this default calls {@link #putTrack} for each track in order and stops at the
     * first failure.
     *
     * @throws IOException if a track's playlist is not stored or the write fails
     */
    default void putTracks(List<StoredTrack> tracks) throws IOException {
        for (StoredTrack track : tracks) putTrack(track);
    }

    /** Removes one track occurrence by key; a key that is not stored is not an error. */
    void deleteTrack(String key) throws IOException;

    /** Finds an occurrence of this track that is already downloaded (status downloaded with a local path), or {@code null}. */
    StoredTrack downloaded(ProviderTrack track) throws IOException;

    /**
     * Replaces one provider snapshot while retaining other playlists and compensating failed writes.
     * Persistent adapters override this boundary with a bulk-write mechanism. This default
     * deletes the playlist, writes the new one and re-adds the tracks; on any failure it restores the previous
     * playlist and tracks (best effort, recovery errors are attached as suppressed) and rethrows.
     *
     * @param replacement the complete new track list for the playlist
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

    /** Releases the underlying files; the store must not be used afterwards. Does not throw. */
    @Override
    void close();
}
