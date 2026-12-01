package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

import java.io.IOException;
import java.util.List;

/** Two-relation persistence contract shared by SQLite and portable CSV catalog adapters. */
public interface CatalogStore extends AutoCloseable {
    List<CatalogPlaylist> playlists() throws IOException;
    CatalogPlaylist playlist(String url) throws IOException;
    void putPlaylist(CatalogPlaylist playlist) throws IOException;
    List<CatalogSong> songs(String playlistUrl) throws IOException;
    void putSong(CatalogSong song) throws IOException;
    CatalogSong downloaded(RemoteTrack track) throws IOException;

    @Override
    void close();
}
