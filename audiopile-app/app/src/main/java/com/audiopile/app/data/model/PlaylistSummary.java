package com.audiopile.app.data.model;

import java.util.Objects;

public final class PlaylistSummary {
    private final String name;
    private final String fileName;
    private final String documentUri;
    private final int songCount;
    private final long lastModified;

    public PlaylistSummary(
            String name,
            String fileName,
            String documentUri,
            int songCount,
            long lastModified) {
        this.name = Objects.requireNonNull(name, "name");
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.documentUri = Objects.requireNonNull(documentUri, "documentUri");
        this.songCount = songCount;
        this.lastModified = lastModified;
    }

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
