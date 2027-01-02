package com.audiopile.app.data.model;

import com.audiopile.core.library.PlaylistNames;
import com.audiopile.core.model.StoredPlaylist;

import java.util.Objects;

public final class PlaylistSummary {
    private final String name;
    private final String fileName;
    private final String documentUri;
    private final int trackCount;
    private final long lastModified;
    private final StoredPlaylist remotePlaylist;

    public PlaylistSummary(
            String name,
            String fileName,
            String documentUri,
            int trackCount,
            long lastModified) {
        this(name, fileName, documentUri, trackCount, lastModified, null);
    }

    private PlaylistSummary(String name, String fileName, String documentUri, int trackCount,
            long lastModified, StoredPlaylist remotePlaylist) {
        this.name = Objects.requireNonNull(name, "name");
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.documentUri = Objects.requireNonNull(documentUri, "documentUri");
        this.trackCount = trackCount;
        this.lastModified = lastModified;
        this.remotePlaylist = remotePlaylist;
    }

    /** Creates the summary of a remote playlist, which has no playlist file of its own. */
    public static PlaylistSummary remote(StoredPlaylist playlist, int trackCount) {
        return new PlaylistSummary(playlist.name(), playlist.name(), "",
                trackCount, playlist.updatedAt(), playlist);
    }

    public boolean isRemote() { return remotePlaylist != null; }

    /** Whether this is the local Favourites playlist, matched by name in any letter case like the repository does. */
    public boolean isFavourites() { return !isRemote() && name.equalsIgnoreCase(PlaylistNames.FAVOURITES); }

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

    public int getTrackCount() {
        return trackCount;
    }

    public long getLastModified() {
        return lastModified;
    }
}
