package com.audiopile.app.data.storage;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.data.model.PlaylistSummary;
import com.audiopile.app.importing.RemoteTrack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Reads remote playlist snapshots from the selected catalog without editing local M3U files. */
public final class RemotePlaylistRepository {
    public interface StoreFactory {
        CatalogStore open() throws IOException;
    }

    private final StoreFactory stores;

    public RemotePlaylistRepository(StoreFactory stores) {
        this.stores = stores;
    }

    /** Load remote playlist metadata with aggregate counts rather than materializing every song.
     * Source URLs identify rows independently of whether a local M3U has been published.
     */
    public List<PlaylistSummary> loadPlaylistSummaries() throws StorageException {
        try (CatalogStore store = stores.open()) {
            Map<String, Integer> counts = store.songCounts();
            List<PlaylistSummary> result = new ArrayList<>();
            for (CatalogPlaylist playlist : store.playlists()) {
                result.add(PlaylistSummary.remote(playlist, counts.getOrDefault(playlist.url(), 0)));
            }
            return result;
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to read remote playlists.", exception);
        }
    }

    /** Read all catalog occurrences, including songs without downloaded audio, in source order.
     * Completed audio retains its path as metadata; membership remains catalog-owned.
     */
    public PlaylistDocument loadPlaylist(String url) throws StorageException {
        try (CatalogStore store = stores.open()) {
            CatalogPlaylist playlist = store.playlist(url);
            if (playlist == null) throw new StorageException("The remote playlist is no longer in the catalog.");
            List<PlaylistEntry> entries = new ArrayList<>();
            for (CatalogSong song : store.songs(url)) {
                RemoteTrack track = song.track();
                String path = CatalogSong.DOWNLOADED.equals(song.status()) ? song.localPath() : "";
                entries.add(new PlaylistEntry(path, track.title(), track.artist(),
                        track.durationSeconds(), song.key()));
            }
            return new PlaylistDocument(playlist.name(), url, entries);
        } catch (IOException | SecurityException exception) {
            throw new StorageException("Unable to read the remote playlist.", exception);
        }
    }
}
