package com.audiopile.core.store;

import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.List;
import java.util.Map;
/** Records pending phone-side store changes before delegating mutations to SQLite. */
final class ChangeTrackingPlaylistStore implements PlaylistStore {
    interface BeforeChange {
        void mark() throws IOException;
    }

    private final PlaylistStore delegate;
    private final BeforeChange beforeChange;

    ChangeTrackingPlaylistStore(PlaylistStore delegate, BeforeChange beforeChange) {
        this.delegate = delegate;
        this.beforeChange = beforeChange;
    }

    @Override public List<StoredPlaylist> playlists() throws IOException { return delegate.playlists(); }
    @Override public StoredPlaylist playlist(String url) throws IOException { return delegate.playlist(url); }
    @Override public List<StoredTrack> tracks(String url) throws IOException { return delegate.tracks(url); }
    @Override public StoredTrack downloaded(ProviderTrack track) throws IOException { return delegate.downloaded(track); }
    @Override public Map<String, Integer> trackCounts() throws IOException { return delegate.trackCounts(); }

    @Override public void putPlaylist(StoredPlaylist playlist) throws IOException {
        beforeChange.mark();
        delegate.putPlaylist(playlist);
    }

    @Override public void putTrack(StoredTrack track) throws IOException {
        beforeChange.mark();
        delegate.putTrack(track);
    }

    @Override public void deletePlaylist(String url) throws IOException {
        beforeChange.mark();
        delegate.deletePlaylist(url);
    }

    @Override public void deleteTrack(String key) throws IOException {
        beforeChange.mark();
        delegate.deleteTrack(key);
    }

    @Override public void replacePlaylist(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException {
        beforeChange.mark();
        delegate.replacePlaylist(playlist, tracks);
    }

    @Override public void close() { delegate.close(); }
}
