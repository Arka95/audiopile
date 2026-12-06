package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Saves combined local membership before removing the dragged playlist document. */
public final class PlaylistMerge {
    public interface Files {
        PlaylistDocument load(String uri) throws StorageException;
        void save(PlaylistDocument target, List<PlaylistEntry> entries) throws StorageException;
        void delete(PlaylistDocument source) throws StorageException;
    }

    private PlaylistMerge() {}

    /** Append previously absent source paths in order, retaining the target's existing occurrences.
     * A failed save keeps the source; a failed deletion leaves both copies available for retry.
     */
    public static void merge(Files files, String sourceUri, String targetUri) throws StorageException {
        PlaylistDocument source = files.load(sourceUri);
        PlaylistDocument target = files.load(targetUri);
        if (source.getDocumentUri().equals(target.getDocumentUri())) {
            throw new StorageException("Choose two different local playlists.");
        }
        List<PlaylistEntry> combined = new ArrayList<>(target.getEntries());
        Set<String> paths = new HashSet<>();
        for (PlaylistEntry entry : combined) paths.add(normalize(entry.getPath()));
        for (PlaylistEntry entry : source.getEntries()) {
            if (paths.add(normalize(entry.getPath()))) combined.add(entry);
        }
        files.save(target, List.copyOf(combined));
        try {
            files.delete(source);
        } catch (StorageException exception) {
            throw new StorageException(
                    "Songs were merged, but the original playlist could not be removed. Retry the merge to finish.",
                    exception);
        }
    }

    private static String normalize(String path) {
        return path.replace('\\', '/').trim().toLowerCase(Locale.ROOT);
    }
}
