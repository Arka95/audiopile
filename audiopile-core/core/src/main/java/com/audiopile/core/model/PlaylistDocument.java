package com.audiopile.core.model;

import java.util.List;
import java.util.Objects;
/**
 * Immutable view of one published playlist: its display name, where the playlist file lives and its entries.
 *
 * <p>The constructor copies the entry list, so later changes to the caller's list do not leak in.
 */
public final class PlaylistDocument {
    private final String name;
    private final String documentUri;
    private final List<PlaylistEntry> entries;

    /** Requires a non-null name and document URI and takes an immutable copy of {@code entries} (in file order). */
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
