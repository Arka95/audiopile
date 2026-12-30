package com.audiopile.app.data.model;

import com.audiopile.core.model.StoredPlaylist;

import java.util.Objects;

public final class PlaylistSummary {
    private final String name;
    private final String fileName;
    private final String documentUri;
    private final int songCount;
    private final long lastModified;
    private final StoredPlaylist remotePlaylist;

    public PlaylistSummary(
            String name,
            String fileName,
            String documentUri,
            int songCount,
            long lastModified) {
        this(name, fileName, documentUri, songCount, lastModified, null);
    }

    private PlaylistSummary(String name, String fileName, String documentUri, int songCount,
            long lastModified, StoredPlaylist remotePlaylist) {
        this.name = Objects.requireNonNull(name, "name");
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.documentUri = Objects.requireNonNull(documentUri, "documentUri");
        this.songCount = songCount;
        this.lastModified = lastModified;
        this.remotePlaylist = remotePlaylist;
    }

    public static PlaylistSummary remote(StoredPlaylist playlist, int songCount) {
        return new PlaylistSummary(playlist.name(), playlist.name(), playlist.documentUri(),
                songCount, playlist.updatedAt(), playlist);
    }

    public boolean isRemote() { return remotePlaylist != null; }
    public StoredPlaylist getRemotePlaylist() { return remotePlaylist; }
    public String getIdentity() { return isRemote() ? "remote:" + remotePlaylist.url() : "local:" + documentUri; }

    public String getName() {
        return name;
    }

    public String getFileName() {
        return fileName;
    }

    public String getDocumentUri() {
        return documentUri;
    }

    public int getSongCount() {
        return songCount;
    }

    public long getLastModified() {
        return lastModified;
    }
}
