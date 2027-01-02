package com.audiopile.core.library;

import com.audiopile.core.importing.PlaylistPublication;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.PlaylistDocument;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.StoredPlaylist;
import java.io.IOException;
import java.util.List;
/**
 * Merges and renames local playlists, and keeps the remote playlists in the Store that belong to them
 * ({@code local_playlist}) pointing at the right one.
 *
 * <p>The host supplies the file access and makes sure no import runs at the same time. Blocking file I/O: call
 * from worker threads.
 *
 * @param <E> the host's own file failure, which reaches the caller unchanged
 */
public final class LocalPlaylists<E extends Exception> {
    /** The host's access to local playlist files, each identified by the URI in its {@link PlaylistDocument}. */
    public interface IFiles<E extends Exception> {
        PlaylistDocument load(String uri) throws E;

        /** Replaces the entries of a loaded playlist, and fails if its file changed since it was loaded. */
        void save(PlaylistDocument playlist, List<PlaylistEntry> entries) throws E;

        /** Deletes a loaded playlist but not its audio, and fails if its file changed since it was loaded. */
        void delete(PlaylistDocument playlist) throws E;

        /** Renames a playlist and returns it with its new name and URI. */
        PlaylistDocument rename(String uri, String name) throws E;
    }

    private final IPlaylistStore store;
    private final IFiles<E> files;

    /** Uses an open Store, which the caller closes. */
    public LocalPlaylists(IPlaylistStore store, IFiles<E> files) {
        this.store = store;
        this.files = files;
    }

    /**
     * Adds the songs of the source that the target does not have to the end of the target, then deletes the source.
     * Remote playlists of the source belong to the target afterwards; a failure puts them back. A failed save keeps
     * the source, and a failed deletion keeps both files, so the merge can be tried again.
     *
     * @throws LibraryException if both are the same playlist, or the source could not be deleted
     */
    public void merge(String sourceUri, String targetUri) throws E, IOException, LibraryException {
        PlaylistDocument source = files.load(sourceUri);
        PlaylistDocument target = files.load(targetUri);
        if (source.getDocumentUri().equals(target.getDocumentUri())) {
            throw new LibraryException("Choose two different local playlists.");
        }
        List<PlaylistEntry> combined = PlaylistPublication.combine(target.getEntries(), source.getEntries());
        List<StoredPlaylist> previous = moveRemotes(source.getName(), target.getName());
        try {
            files.save(target, combined);
            deleteMerged(source);
        } catch (Exception failure) {
            restoreRemotes(previous, failure);
            throw failure;
        }
    }

    /** Deletes the source of a saved merge and explains a failure, because its songs are in both playlists then. */
    private void deleteMerged(PlaylistDocument source) throws LibraryException {
        try {
            files.delete(source);
        } catch (Exception failure) {
            throw new LibraryException(
                    "Songs were merged, but the original playlist could not be removed. Retry the merge to finish.",
                    failure);
        }
    }

    /**
     * Renames a local playlist and returns it. Its remote playlists follow the new name; when they cannot be saved,
     * the file gets its old name back.
     */
    public PlaylistDocument rename(String uri, String name) throws E, IOException {
        String previousName = files.load(uri).getName();
        PlaylistDocument renamed = files.rename(uri, name);
        try {
            moveRemotes(previousName, renamed.getName());
        } catch (IOException | RuntimeException failure) {
            try {
                files.rename(renamed.getDocumentUri(), previousName);
            } catch (Exception recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
        return renamed;
    }

    /**
     * Makes every remote playlist of one local playlist belong to another, in one write, and returns their previous
     * rows.
     */
    private List<StoredPlaylist> moveRemotes(String fromName, String toName) throws IOException {
        List<StoredPlaylist> previous = store.playlists().stream()
                .filter(playlist -> PlaylistPublication.belongsTo(playlist, fromName)).toList();
        if (!previous.isEmpty()) {
            store.putPlaylists(previous.stream().map(playlist -> playlist.withLocalPlaylist(toName)).toList());
        }
        return previous;
    }

    /** Writes the previous rows back after a failed merge; a failure to do so is attached to the original one. */
    private void restoreRemotes(List<StoredPlaylist> previous, Exception failure) {
        if (previous.isEmpty()) return;
        try {
            store.putPlaylists(previous);
        } catch (IOException | RuntimeException recovery) {
            failure.addSuppressed(recovery);
        }
    }
}
