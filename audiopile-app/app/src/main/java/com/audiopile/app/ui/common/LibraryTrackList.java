package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.LibraryTrack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Maintains library search results and selections independently of visible rows. */
public final class LibraryTrackList {
    private List<LibraryTrack> tracks = List.of();
    private List<LibraryTrack> visibleTracks = List.of();
    private final Set<String> availablePaths = new HashSet<>();
    private final Set<String> selectedPaths = new LinkedHashSet<>();
    private String query;
    private String folderPath;
    private List<Folder> folders = List.of();
    private int totalCount;
    private LibraryGroups.Kind groupKind;
    private LibraryGroups.Key selectedGroup;
    private List<LibraryGroups.Group> groups = List.of();
    private String groupName = "";

    /** A child music directory and the number of indexed tracks beneath it. */
    public record Folder(String name, String path, int trackCount) {}

    public LibraryTrackList(String query, List<String> selectedPaths) {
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

    /** Scope browsing to one Music directory using library-relative, case-sensitive paths.
     * Only direct tracks and immediate child folders are exposed at each level.
     */
    public void setFolder(String path) {
        if (path == null || !(path.equals("Music") || path.startsWith("Music/"))
                || List.of(path.split("/", -1)).stream()
                .anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."))) {
            throw new IllegalArgumentException("Expected a directory within Music");
        }
        folderPath = path;
        filter();
    }

    /** Enter a metadata browser or one of its groups using stable identities.
     * The same snapshot remains available when returning to the group index.
     */
    public void setGrouping(LibraryGroups.Kind kind, LibraryGroups.Key selected) {
        groupKind = java.util.Objects.requireNonNull(kind);
        selectedGroup = selected;
        filter();
    }

    private void filter() {
        String normalized = query.strip().toLowerCase(Locale.ROOT);
        List<LibraryTrack> scoped = folderPath == null ? tracks : folderTracks(normalized);
        if (groupKind != null) {
            List<LibraryGroups.Group> all = LibraryGroups.groups(scoped, groupKind);
            groups = selectedGroup == null ? all.stream().filter(group ->
                    group.name().toLowerCase(Locale.ROOT).contains(normalized)
                            || group.artist().toLowerCase(Locale.ROOT).contains(normalized)).toList() : List.of();
            if (selectedGroup == null) {
                totalCount = scoped.size();
                visibleTracks = List.of();
                return;
            }
            var group = all.stream().filter(item -> item.key().equals(selectedGroup)).findFirst();
            groupName = group.map(LibraryGroups.Group::name).orElse(selectedGroup.name());
            scoped = group.map(LibraryGroups.Group::tracks).orElse(List.of());
        }
        totalCount = scoped.size();
        visibleTracks = normalized.isEmpty() ? scoped : scoped.stream().filter(track ->
                track.getDisplayName().toLowerCase(Locale.ROOT).contains(normalized)
                        || track.getLibraryPath().toLowerCase(Locale.ROOT).contains(normalized)).toList();
    }

    /** Group indexed descendants without scanning storage again.
     * A trailing slash boundary keeps similarly named sibling directories separate.
     */
    private List<LibraryTrack> folderTracks(String query) {
        String prefix = folderPath + "/";
        List<LibraryTrack> direct = new ArrayList<>();
        Map<String, Integer> counts = new HashMap<>();
        for (LibraryTrack track : tracks) {
            String path = track.getLibraryPath();
            if (!path.startsWith(prefix)) continue;
            int separator = path.indexOf('/', prefix.length());
            if (separator < 0) direct.add(track);
            else counts.merge(path.substring(prefix.length(), separator), 1, Integer::sum);
        }
        folders = counts.entrySet().stream()
                .filter(entry -> entry.getKey().toLowerCase(Locale.ROOT).contains(query))
                .map(entry -> new Folder(entry.getKey(), prefix + entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(Folder::name, String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(Folder::name)).toList();
        return direct;
    }

    /** Toggle a known file by its stable playlist path.
     * A stale row cannot select a file absent from the current library.
     */
    public void toggleSelection(String path) {
        if (availablePaths.contains(path) && !selectedPaths.add(path)) selectedPaths.remove(path);
    }

    public String getQuery() { return query; }
    public int getTotalCount() { return totalCount; }
    public String getFolderPath() { return folderPath; }
    public List<Folder> getFolders() { return folders; }
    public LibraryGroups.Kind getGroupKind() { return groupKind; }
    public LibraryGroups.Key getSelectedGroup() { return selectedGroup; }
    public List<LibraryGroups.Group> getGroups() { return groups; }
    public String getGroupName() { return groupName; }
    public List<LibraryTrack> getVisibleTracks() { return visibleTracks; }
    public ArrayList<String> getSelectedPaths() { return new ArrayList<>(selectedPaths); }
}
