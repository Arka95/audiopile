package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Records pending phone-side catalog changes before delegating mutations to SQLite. */
final class ChangeTrackedCatalogStore implements CatalogStore {
    interface BeforeChange {
        void mark() throws IOException;
    }

    private final CatalogStore delegate;
    private final BeforeChange beforeChange;

    ChangeTrackedCatalogStore(CatalogStore delegate, BeforeChange beforeChange) {
        this.delegate = delegate;
        this.beforeChange = beforeChange;
    }

    @Override public List<CatalogPlaylist> playlists() throws IOException { return delegate.playlists(); }
    @Override public CatalogPlaylist playlist(String url) throws IOException { return delegate.playlist(url); }
    @Override public List<CatalogSong> songs(String url) throws IOException { return delegate.songs(url); }
    @Override public CatalogSong downloaded(RemoteTrack track) throws IOException { return delegate.downloaded(track); }
    @Override public Map<String, Integer> songCounts() throws IOException { return delegate.songCounts(); }

    @Override public void putPlaylist(CatalogPlaylist playlist) throws IOException {
        beforeChange.mark();
        delegate.putPlaylist(playlist);
    }

    @Override public void putSong(CatalogSong song) throws IOException {
        beforeChange.mark();
        delegate.putSong(song);
    }

    @Override public void deletePlaylist(String url) throws IOException {
        beforeChange.mark();
        delegate.deletePlaylist(url);
    }

    @Override public void deleteSong(String key) throws IOException {
        beforeChange.mark();
        delegate.deleteSong(key);
    }

    @Override public void replacePlaylist(CatalogPlaylist playlist, List<CatalogSong> songs) throws IOException {
        beforeChange.mark();
        delegate.replacePlaylist(playlist, songs);
    }

    @Override public void close() { delegate.close(); }
}
