package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Reads remote playlist snapshots from the selected Store without editing local M3U files. */
public final class RemotePlaylistRepository {
    public interface StoreFactory {
        IPlaylistStore open() throws IOException;
    }

    private final StoreFactory stores;

    public RemotePlaylistRepository(StoreFactory stores) {
        this.stores = stores;
    }

    /** Loads remote playlist metadata with the Track count of each playlist.
     * Source URLs identify rows independently of whether a local M3U has been published.
     */
    public List<PlaylistSummary> loadPlaylistSummaries() throws StorageException {
        try (IPlaylistStore store = stores.open()) {
            List<PlaylistSummary> result = new ArrayList<>();
            for (StoredPlaylist playlist : store.playlists()) {
                result.add(PlaylistSummary.remote(playlist, store.tracks(playlist.url()).size()));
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
        try (IPlaylistStore store = stores.open()) {
            StoredPlaylist playlist = store.playlist(url);
            if (playlist == null) throw new StorageException("The remote playlist is no longer in the Store.");
            List<PlaylistEntry> entries = new ArrayList<>();
            for (StoredTrack stored : store.tracks(url)) {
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
