package com.audiopile.app.data.storage;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.library.LibraryException;
import com.audiopile.core.library.LocalPlaylists;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.PlaylistDocument;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.Lock;

/**
 * Coordinates playlist sync, deletion, merging and renaming without touching audio, and refuses changes while imports
 * run. Core's {@link LocalPlaylists} does the merging and renaming.
 */
public final class PlaylistActions {
    public enum Action { SYNC, DELETE }
    public enum Outcome { DOWNLOAD_QUEUED, SYNC_QUEUED, SYNC_ALREADY_ACTIVE, DELETED, MERGED, RENAMED }
    public record Target(String identity, boolean remote) {
        public Target {
            if (identity == null || identity.isBlank()) throw new IllegalArgumentException("Missing playlist identity.");
        }
    }

    /** Opens the Store of the selected library; the caller closes it. */
    public interface IStores {
        IPlaylistStore open() throws IOException;
    }

    /** The app's local playlist files: what core needs to merge and rename them, plus deletion by URI. */
    public interface ILocalFiles extends LocalPlaylists.IFiles<StorageException> {
        void delete(String documentUri) throws StorageException;
    }

    public interface IJobs {
        /** Stands for every stored remote playlist in {@link #activeSources()} while an all-playlists sync is unfinished. */
        String ALL_SOURCES = "*";

        Set<String> activeSources() throws IOException;
        void sync(PlaylistLink playlist) throws IOException;
    }

    private final IStores stores;
    private final ILocalFiles files;
    private final IJobs jobs;
    private final Lock libraryLock;

    public PlaylistActions(IStores stores, ILocalFiles files, IJobs jobs, Lock libraryLock) {
        this.stores = stores;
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

    /** Check canonical links against the Store and send new and existing sources to the same worker.
     * Existing imports keep their checkpoints, and active sources are not queued twice.
     */
    public synchronized Outcome addOrSync(List<PlaylistLink> playlists) throws StorageException {
        try {
            Set<String> active = jobs.activeSources();
            List<PlaylistLink> pending = new ArrayList<>();
            boolean hasNewSource = false;
            try (IPlaylistStore store = stores.open()) {
                for (PlaylistLink playlist : new LinkedHashSet<>(playlists)) {
                    boolean stored = store.playlist(playlist.url()) != null;
                    if (isActive(active, playlist.url(), stored)) continue;
                    if (!stored) hasNewSource = true;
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
            try (IPlaylistStore store = stores.open()) {
                new LocalPlaylists<>(store, files).merge(source.identity(), target.identity());
            }
            return Outcome.MERGED;
        } catch (LibraryException exception) {
            throw new StorageException(exception.getMessage(), exception);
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
        String name = PlaylistNameChecks.validate(requestedName);
        if (!libraryLock.tryLock()) throw busy();
        try {
            if (!jobs.activeSources().isEmpty()) throw busy();
            try (IPlaylistStore store = stores.open()) {
                return new LocalPlaylists<>(store, files).rename(target.identity(), name);
            }
        } catch (IOException | SecurityException | IllegalArgumentException exception) {
            throw new StorageException("Unable to rename the playlist. Check library access and try again.", exception);
        } finally {
            libraryLock.unlock();
        }
    }

    private Outcome sync(Target target) throws IOException, StorageException {
        if (!target.remote()) throw new StorageException("Only remote playlists can be synced.");
        PlaylistLink source;
        try (IPlaylistStore store = stores.open()) {
            StoredPlaylist linked = store.playlist(target.identity());
            if (linked == null) {
                throw new StorageException("The remote playlist is no longer in the Store.");
            }
            source = new PlaylistLink(linked.url());
        }
        if (isActive(jobs.activeSources(), source.url(), true)) return Outcome.SYNC_ALREADY_ACTIVE;
        jobs.sync(source);
        return Outcome.SYNC_QUEUED;
    }

    /**
     * Whether a job already imports the link: a job names it directly, or an unfinished all-playlists sync covers
     * it because the link is stored (a link not yet in the Store is not part of that sync and is queued normally).
     */
    private static boolean isActive(Set<String> active, String url, boolean stored) {
        return active.contains(url) || (stored && active.contains(IJobs.ALL_SOURCES));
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

    /** Removes the playlist and its Tracks from the Store; the CSV Store writes through, so no export step follows.
     * Downloaded Audio and M3U files are not touched.
     */
    private void deleteRemote(String url) throws IOException {
        try (IPlaylistStore store = stores.open()) {
            store.deletePlaylist(url);
        }
    }

    private static StorageException busy() {
        return new StorageException("Finish or cancel queued downloads before editing playlists.");
    }
}
