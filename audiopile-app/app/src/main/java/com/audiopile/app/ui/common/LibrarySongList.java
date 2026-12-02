package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.LibraryTrack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Maintains library search results and selections independently of visible rows. */
public final class LibrarySongList {
    private List<LibraryTrack> tracks = List.of();
    private List<LibraryTrack> visibleTracks = List.of();
    private final Set<String> availablePaths = new HashSet<>();
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private String query;

    public LibrarySongList(String query, List<String> selectedPaths) {
        this.query = query;
        this.selectedPaths.addAll(selectedPaths);
    }

    /** Replace the complete library snapshot and discard selections for removed files.
     * Filtering uses the current query without discarding hidden selections.
     */
    public void setTracks(List<LibraryTrack> tracks) {
        setTracks(tracks, true);
    }

    /** Publish cached rows without treating an unverified snapshot as authoritative for selections. */
    public void setCachedTracks(List<LibraryTrack> tracks) {
        setTracks(tracks, false);
    }

    private void setTracks(List<LibraryTrack> tracks, boolean pruneSelections) {
        this.tracks = List.copyOf(tracks);
        availablePaths.clear();
        for (LibraryTrack track : tracks) availablePaths.add(track.getRelativePlaylistPath());
        if (pruneSelections) selectedPaths.retainAll(availablePaths);
        filter();
    }

    /** Apply case-insensitive title/filename and path matching to the full snapshot.
     * The unmodified query is retained for restoring the search field.
     */
    public void setQuery(String query) {
        this.query = query;
        filter();
    }

    private void filter() {
        String normalized = query.strip().toLowerCase(Locale.ROOT);
        visibleTracks = normalized.isEmpty() ? tracks : tracks.stream().filter(track ->
                track.getDisplayName().toLowerCase(Locale.ROOT).contains(normalized)
                        || track.getLibraryPath().toLowerCase(Locale.ROOT).contains(normalized)).toList();
    }

    /** Toggle a known file by its stable playlist path.
     * A stale row cannot select a file absent from the current library.
     */
    public void toggleSelection(String path) {
        if (availablePaths.contains(path) && !selectedPaths.add(path)) selectedPaths.remove(path);
    }

    public String getQuery() { return query; }
    public int getTotalCount() { return tracks.size(); }
    public List<LibraryTrack> getVisibleTracks() { return visibleTracks; }
    public ArrayList<String> getSelectedPaths() { return new ArrayList<>(selectedPaths); }
}
