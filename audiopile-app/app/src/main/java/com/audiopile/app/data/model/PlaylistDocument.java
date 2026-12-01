package com.audiopile.app.data.model;

import java.util.List;
import java.util.Objects;

public final class PlaylistDocument {
    private final String name;
    private final String documentUri;
    private final List<PlaylistEntry> entries;

    public PlaylistDocument(String name, String documentUri, List<PlaylistEntry> entries) {
        this.name = Objects.requireNonNull(name, "name");
        this.documentUri = Objects.requireNonNull(documentUri, "documentUri");
        this.entries = List.copyOf(entries);
    }

    public String getName() {
        return name;
    }

    public String getDocumentUri() {
        return documentUri;
    }

    public List<PlaylistEntry> getEntries() {
        return entries;
    }
}
