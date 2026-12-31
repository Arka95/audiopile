package com.audiopile.app.data.storage;

import com.audiopile.core.model.PlaylistDocument;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads remote playlists from the selected Store without editing local M3U files.
 *
 * <p>The parsed Store is kept in memory and reused while the factory reports the same version, so opening several
 * remote playlists parses the CSV files once. The CSV files stay authoritative; nothing here writes them.
 */
public final class RemotePlaylistRepository {
    /** Opens the Store and identifies its current content. */
    public interface IStoreFactory {
        IPlaylistStore open() throws IOException;

        /** Returns a text that changes whenever the stored files change, or "" when that cannot be told reliably. */
        default String version() throws IOException { return ""; }
    }

    private record Contents(String version, Map<String, StoredPlaylist> playlists,
                            Map<String, List<StoredTrack>> tracks) {
        List<StoredTrack> tracks(String url) { return tracks.getOrDefault(url, List.of()); }
    }

    private final IStoreFactory stores;
    private Contents known;

    public RemotePlaylistRepository(IStoreFactory stores) {
        this.stores = stores;
    }

    /**
     * Returns the kept Store content when its version is unchanged, or reads all of it again.
     * The version is taken before reading, so a write during the read leads to another read next time.
     */
    private synchronized Contents contents() throws IOException {
        String version = stores.version();
        if (known != null && !version.isEmpty() && version.equals(known.version())) return known;
        known = null;
        try (IPlaylistStore store = stores.open()) {
            Map<String, StoredPlaylist> playlists = new LinkedHashMap<>();
            for (StoredPlaylist playlist : store.playlists()) playlists.put(playlist.url(), playlist);
            Contents loaded = new Contents(version, playlists, store.tracksByPlaylist());
            if (!version.isEmpty()) known = loaded;
            return loaded;
        }
    }

    /** Loads remote playlist metadata with the Track count of each playlist.
     * Source URLs identify rows independently of whether a local M3U has been published.
     */
    public List<PlaylistSummary> loadPlaylistSummaries() throws StorageException {
        try {
            Contents contents = contents();
            List<PlaylistSummary> result = new ArrayList<>();
            for (StoredPlaylist playlist : contents.playlists().values()) {
                result.add(PlaylistSummary.remote(playlist, contents.tracks(playlist.url()).size()));
            }
            return result;
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to read remote playlists.", exception);
        }
    }

    /** Reads all Store occurrences, including Tracks without downloaded Audio, in source order.
     * Completed Audio retains its path as metadata; membership remains Store-owned.
     */
    public PlaylistDocument loadPlaylist(String url) throws StorageException {
        try {
            Contents contents = contents();
            StoredPlaylist playlist = contents.playlists().get(url);
            if (playlist == null) throw new StorageException("The remote playlist is no longer in the Store.");
            List<PlaylistEntry> entries = new ArrayList<>();
            for (StoredTrack stored : contents.tracks(url)) {
                ProviderTrack track = stored.track();
                String path = StoredTrack.DOWNLOADED.equals(stored.status()) ? stored.localPath() : "";
                entries.add(new PlaylistEntry(path, track.title(), track.artist(),
                        track.durationSeconds(), stored.key()));
            }
            return new PlaylistDocument(playlist.name(), url, entries);
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to read the remote playlist.", exception);
        }
    }
}
