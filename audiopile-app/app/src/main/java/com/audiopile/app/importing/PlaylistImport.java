package com.audiopile.app.importing;

/** Provider-independent import port consumed by the shared workflow's import action. */
@FunctionalInterface
public interface PlaylistImport {
    default Playlist canonical(Playlist playlist) { return playlist; }
    RemotePlaylist importPlaylist(Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception;
}
