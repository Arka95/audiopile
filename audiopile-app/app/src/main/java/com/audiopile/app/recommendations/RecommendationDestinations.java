package com.audiopile.app.recommendations;

import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistSummary;

import java.util.List;

/** Captures one song's alternate local destinations; selection never falls back to a name or new root. */
public record RecommendationDestinations(OnlineSong song, String root, String sourceName, String sourceUri,
                                        List<PlaylistSummary> playlists) {
    public RecommendationDestinations {
        playlists = playlists.stream().filter(playlist -> !playlist.isRemote()
                && !playlist.getDocumentUri().equals(sourceUri)
                && !playlist.getName().equals(sourceName)).toList();
    }

    /** Resolve only an offered document while both captured library and source screen are unchanged. */
    public PlaylistDocument select(String currentRoot, String currentSourceUri, String chosenUri) {
        if (!root.equals(currentRoot) || !sourceUri.equals(currentSourceUri)) {
            throw new IllegalArgumentException("The selected library or playlist changed. Choose a destination again.");
        }
        return playlists.stream().filter(playlist -> playlist.getDocumentUri().equals(chosenUri))
                .findFirst().map(playlist -> new PlaylistDocument(
                        playlist.getName(), playlist.getDocumentUri(), List.of()))
                .orElseThrow(() -> new IllegalArgumentException("Choose another writable local playlist."));
    }
}
