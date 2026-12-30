package com.audiopile.app.data.storage;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.app.data.model.PlaylistDocument;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.Lock;

/** Coordinates individual playlist sync and view-scoped deletion without touching audio. */
public final class PlaylistActions {
    public enum Action { SYNC, DELETE }
    public enum Outcome { DOWNLOAD_QUEUED, SYNC_QUEUED, SYNC_ALREADY_ACTIVE, DELETED, MERGED, RENAMED }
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
        default PlaylistDocument rename(String documentUri, String name) throws StorageException {
            throw new StorageException("Playlist renaming is unavailable.");
        }
        default void merge(String sourceUri, String targetUri) throws StorageException {
            throw new StorageException("Playlist merging is unavailable.");
        }
    }

    public interface Jobs {
        Set<String> activeSources() throws IOException;
        void sync(PlaylistLink playlist) throws IOException;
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

    /** Check canonical links against the catalog and send new and existing sources to the same worker.
     * Existing imports keep their checkpoints, and active sources are not queued twice.
     */
    public synchronized Outcome addOrSync(List<PlaylistLink> playlists) throws StorageException {
        try {
            Set<String> active = jobs.activeSources();
            List<PlaylistLink> pending = new ArrayList<>();
            boolean hasNewSource = false;
            try (CatalogStore store = catalogs.open()) {
                for (PlaylistLink playlist : new LinkedHashSet<>(playlists)) {
                    if (active.contains(playlist.url())) continue;
                    if (store.playlist(playlist.url()) == null) hasNewSource = true;
                    pending.add(playlist);
                }
            }
            if (pending.isEmpty()) return Outcome.SYNC_ALREADY_ACTIVE;
            for (PlaylistLink playlist : pending) jobs.sync(playlist);
            return hasNewSource ? Outcome.DOWNLOAD_QUEUED : Outcome.SYNC_QUEUED;
        } catch (IOException | SecurityException | IllegalArgumentException exception) {
            throw new StorageException("Unable to queue playlists. Check library access and try again.", exception);
        }
    }

    /** Merge two local targets only while imports and configuration changes are inactive.
     * The destination is the playlist beneath the dragged source.
     */
    public synchronized Outcome merge(Target source, Target target) throws StorageException {
        if (source.remote() || target.remote() || source.identity().equals(target.identity())) {
            throw new StorageException("Choose two different local playlists.");
        }
        if (!libraryLock.tryLock()) throw busy();
        try {
            if (!jobs.activeSources().isEmpty()) throw busy();
            files.merge(source.identity(), target.identity());
            return Outcome.MERGED;
        } catch (IOException | SecurityException | IllegalArgumentException exception) {
            throw new StorageException("Unable to merge playlists. Check library access and try again.", exception);
        } finally {
            libraryLock.unlock();
        }
    }

    /** Rename only a local document while downloads and configuration mutations are inactive.
     * Validation happens before storage access and the result includes a potentially changed URI.
     */
    public synchronized PlaylistDocument rename(Target target, String requestedName) throws StorageException {
        if (target.remote()) throw new StorageException("Only local playlists can be renamed.");
        String name = PlaylistNames.validate(requestedName);
        if (!libraryLock.tryLock()) throw busy();
        try {
            if (!jobs.activeSources().isEmpty()) throw busy();
            return files.rename(target.identity(), name);
        } catch (IOException | SecurityException | IllegalArgumentException exception) {
            throw new StorageException("Unable to rename the playlist. Check library access and try again.", exception);
        } finally {
            libraryLock.unlock();
        }
    }

    private Outcome sync(Target target) throws IOException, StorageException {
        if (!target.remote()) throw new StorageException("Only remote playlists can be synced.");
        PlaylistLink source;
        try (CatalogStore store = catalogs.open()) {
            CatalogPlaylist linked = store.playlist(target.identity());
            if (linked == null) {
                throw new StorageException("The remote playlist is no longer in the catalog.");
            }
            source = new PlaylistLink(linked.url());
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
        return new StorageException("Finish or cancel queued downloads before editing playlists.");
    }
}
