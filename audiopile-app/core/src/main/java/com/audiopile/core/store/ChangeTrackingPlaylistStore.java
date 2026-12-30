package com.audiopile.core.store;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.List;
/**
 * Decorator over another {@link IPlaylistStore} that marks the store dirty before every mutation.
 *
 * <p>Responsible for one invariant: the "unexported local changes" flag (see {@link PortableStoreExport#markDirty})
 * is persisted before the delegate is changed, so a crash between the two can only leave a spurious
 * dirty flag, never a change the portable-file reconciliation does not know about. Reads pass straight through.
 * Thread-safety is that of the delegate.
 */
final class ChangeTrackingPlaylistStore implements IPlaylistStore {
    /** Hook called before each mutation; throwing aborts the mutation. */
    interface IBeforeChange {
        /** Persists the dirty marker; must be cheap when already marked, because it runs on every change. */
        void mark() throws IOException;
    }

    private final IPlaylistStore delegate;
    private final IBeforeChange beforeChange;

    /** Wraps {@code delegate}; {@code beforeChange} runs ahead of every put, delete and replace. */
    ChangeTrackingPlaylistStore(IPlaylistStore delegate, IBeforeChange beforeChange) {
        this.delegate = delegate;
        this.beforeChange = beforeChange;
    }

    @Override public List<StoredPlaylist> playlists() throws IOException { return delegate.playlists(); }
    @Override public StoredPlaylist playlist(String url) throws IOException { return delegate.playlist(url); }
    @Override public List<StoredTrack> tracks(String url) throws IOException { return delegate.tracks(url); }
    @Override public StoredTrack downloaded(ProviderTrack track) throws IOException { return delegate.downloaded(track); }

    /** Marks the store dirty, then upserts the playlist in the delegate. */
    @Override public void putPlaylist(StoredPlaylist playlist) throws IOException {
        beforeChange.mark();
        delegate.putPlaylist(playlist);
    }

    /** Marks the store dirty, then upserts the track occurrence in the delegate. */
    @Override public void putTrack(StoredTrack track) throws IOException {
        beforeChange.mark();
        delegate.putTrack(track);
    }

    /** Marks the store dirty, then deletes the playlist and its tracks in the delegate. */
    @Override public void deletePlaylist(String url) throws IOException {
        beforeChange.mark();
        delegate.deletePlaylist(url);
    }

    /** Marks the store dirty, then deletes one track occurrence in the delegate. */
    @Override public void deleteTrack(String key) throws IOException {
        beforeChange.mark();
        delegate.deleteTrack(key);
    }

    /** Marks the store dirty, then lets the delegate replace the snapshot with its own atomic mechanism (rather than the default put/delete sequence). */
    @Override public void replacePlaylist(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException {
        beforeChange.mark();
        delegate.replacePlaylist(playlist, tracks);
    }

    @Override public void close() { delegate.close(); }
}
