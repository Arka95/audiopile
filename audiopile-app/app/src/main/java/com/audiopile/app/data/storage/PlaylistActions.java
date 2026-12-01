package com.audiopile.app.data.storage;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.importing.Playlist;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.Lock;

/** Coordinates individual playlist sync and view-scoped deletion without touching audio. */
public final class PlaylistActions {
    public enum Action { SYNC, DELETE }
    public enum Outcome { SYNC_QUEUED, SYNC_ALREADY_ACTIVE, DELETED }
    public record Target(String identity, boolean remote) {
        public Target {
            if (identity == null || identity.isBlank()) throw new IllegalArgumentException("Missing playlist identity.");
        }
    }

    public interface Catalogs {
        CatalogStore open() throws IOException;
        void export(CatalogStore store) throws IOException;
    }

    public interface LocalFiles {
        void delete(String documentUri) throws StorageException;
    }

    public interface Jobs {
        Set<String> activeSources() throws IOException;
        void sync(Playlist playlist) throws IOException;
    }

    private final Catalogs catalogs;
    private final LocalFiles files;
    private final Jobs jobs;
    private final Lock libraryLock;

    public PlaylistActions(Catalogs catalogs, LocalFiles files, Jobs jobs, Lock libraryLock) {
        this.catalogs = catalogs;
        this.files = files;
        this.jobs = jobs;
        this.libraryLock = libraryLock;
    }

    /** Resolve imported source identities for sync or remove only the selected representation.
     * Injected storage and job boundaries keep filesystem and worker effects explicit.
     */
    public synchronized Outcome perform(Action action, Target target) throws StorageException {
        try {
            return action == Action.SYNC ? sync(target) : delete(target);
        } catch (IOException | SecurityException | IllegalArgumentException exception) {
            throw new StorageException("Unable to update the playlist. Check library access and try again.", exception);
        }
    }

    private Outcome sync(Target target) throws IOException, StorageException {
        Playlist source;
        try (CatalogStore store = catalogs.open()) {
            CatalogPlaylist linked = null;
            if (target.remote()) {
                linked = store.playlist(target.identity());
            } else {
                for (CatalogPlaylist playlist : store.playlists()) {
                    if (target.identity().equals(playlist.documentUri())) {
                        linked = playlist;
                        break;
                    }
                }
            }
            if (linked == null) {
                throw new StorageException(target.remote()
                        ? "The remote playlist is no longer in the catalog."
                        : "This local playlist has no linked source. Add its playlist link from Downloads to sync it.");
            }
            source = new Playlist(linked.url());
        }
        if (jobs.activeSources().contains(source.url())) return Outcome.SYNC_ALREADY_ACTIVE;
        jobs.sync(source);
        return Outcome.SYNC_QUEUED;
    }

    private Outcome delete(Target target) throws IOException, StorageException {
        if (!libraryLock.tryLock()) throw busy();
        try {
            if (!jobs.activeSources().isEmpty()) throw busy();
            if (target.remote()) {
                deleteRemote(target.identity());
            } else {
                files.delete(target.identity());
            }
            return Outcome.DELETED;
        } finally {
            libraryLock.unlock();
        }
    }

    /** Preserve catalog checkpoints if portable export fails after a database deletion.
     * Re-exporting the restored source also repairs a partially written portable snapshot.
     */
    private void deleteRemote(String url) throws IOException {
        try (CatalogStore store = catalogs.open()) {
            CatalogPlaylist original = store.playlist(url);
            if (original == null) return;
            List<CatalogSong> songs = store.songs(url);
            store.deletePlaylist(url);
            try {
                catalogs.export(store);
            } catch (IOException | RuntimeException exception) {
                try {
                    store.putPlaylist(original);
                    for (CatalogSong song : songs) store.putSong(song);
                    catalogs.export(store);
                } catch (IOException | RuntimeException recovery) {
                    exception.addSuppressed(recovery);
                }
                throw exception;
            }
        }
    }

    private static StorageException busy() {
        return new StorageException("Finish or cancel queued downloads before deleting playlists.");
    }
}
