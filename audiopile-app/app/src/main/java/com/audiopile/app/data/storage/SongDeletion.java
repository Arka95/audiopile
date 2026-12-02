package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Removes every local membership and checkpoint before deleting the audio file last. */
public final class SongDeletion {
    public interface Storage {
        List<PlaylistDocument> playlists() throws StorageException;
        String writePlaylist(String uri, List<PlaylistEntry> entries) throws StorageException;
        void clearCheckpoints() throws StorageException;
        void restoreCheckpoints() throws StorageException;
        void deleteFile() throws StorageException;
    }

    private record Written(PlaylistDocument original, String updatedUri) {}
    private SongDeletion() {}

    /** Prepare all affected playlists, then checkpoint metadata before deleting the file.
     * Failures compensate prior edits while the original audio still exists.
     */
    public static void delete(Storage storage, String path) throws StorageException {
        List<PlaylistDocument> playlists = storage.playlists();
        List<Written> changed = new ArrayList<>();
        boolean metadataStarted = false;
        try {
            for (PlaylistDocument playlist : playlists) {
                List<PlaylistEntry> kept = playlist.getEntries().stream()
                        .filter(entry -> !pathKey(entry.getPath()).equals(pathKey(path))).toList();
                if (kept.size() == playlist.getEntries().size()) continue;
                changed.add(new Written(playlist, playlist.getDocumentUri()));
                String updated = storage.writePlaylist(playlist.getDocumentUri(), kept);
                changed.set(changed.size() - 1, new Written(playlist, updated));
            }
            metadataStarted = true;
            storage.clearCheckpoints();
            storage.deleteFile();
        } catch (Exception failure) {
            if (metadataStarted) {
                try { storage.restoreCheckpoints(); }
                catch (Exception rollback) { failure.addSuppressed(rollback); }
            }
            for (int index = changed.size() - 1; index >= 0; index--) {
                Written written = changed.get(index);
                try { storage.writePlaylist(written.updatedUri, written.original.getEntries()); }
                catch (Exception rollback) { failure.addSuppressed(rollback); }
            }
            if (failure instanceof StorageException storageFailure) throw storageFailure;
            throw new StorageException("Unable to delete the song. Refresh the library and try again.", failure);
        }
    }

    static String pathKey(String path) {
        return path.replace('\\', '/').strip().toLowerCase(Locale.ROOT);
    }
}
