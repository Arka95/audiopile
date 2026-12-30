package com.audiopile.core.library;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.IStateStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.Test;
/** Metadata export is only needed for stores that do not already keep the portable CSV files current. */
public class ImportLibraryTest {
    private static final String URL = "https://example.com/playlist";

    @Test public void portableCsvStoreIsReconciledButNotExportedAgain() throws Exception {
        MemoryRoot root = new MemoryRoot();
        MemoryState state = new MemoryState();
        ImportMetrics metrics = new ImportMetrics("run");
        ImportLibrary library = new ImportLibrary(root, state, new Object(), metrics);

        try (CsvPlaylistStore store = new CsvPlaylistStore(root.csvFiles())) {
            store.putPlaylist(new StoredPlaylist(URL, "Playlist", "", false, -1, 0));
            assertTrue(store.writesPortableFiles());

            library.exportMetadata(store);
        }

        assertTrue(metrics.snapshot().stages().containsKey("tracker_reconcile"));
        assertFalse(metrics.snapshot().stages().containsKey("store_export"));
        assertTrue(state.values.isEmpty());
    }

    @Test public void storeWithoutPortableFilesIsExportedToTheLibraryRoot() throws Exception {
        MemoryRoot root = new MemoryRoot();
        MemoryState state = new MemoryState();
        ImportMetrics metrics = new ImportMetrics("run");
        ImportLibrary library = new ImportLibrary(root, state, new Object(), metrics);
        Map<String, String> storeFiles = new HashMap<>();

        try (NonPortableStore store = new NonPortableStore(new CsvPlaylistStore(memoryFiles(storeFiles)))) {
            store.putPlaylist(new StoredPlaylist(URL, "Playlist", "", false, -1, 0));
            store.putTrack(StoredTrack.pending("key", URL, new ProviderTrack("id", "Track", "Artist", "Album", 0, 1, "")));
            assertFalse(store.writesPortableFiles());

            library.exportMetadata(store);
        }

        assertTrue(metrics.snapshot().stages().containsKey("store_export"));
        assertTrue(root.csv.get(CsvPlaylistStore.PLAYLIST_FILE).contains(URL));
        assertTrue(root.csv.get(CsvPlaylistStore.TRACK_FILE).contains("Track"));
        assertFalse(state.values.isEmpty());
    }

    private static ITextFiles memoryFiles(Map<String, String> files) {
        return new ITextFiles() {
            @Override public String read(String name) { return files.getOrDefault(name, ""); }
            @Override public void write(String name, String text) { files.put(name, text); }
        };
    }

    /** Behaves like a database-backed store: all data operations delegate, portable files are not kept current. */
    private static final class NonPortableStore implements IPlaylistStore {
        private final IPlaylistStore delegate;

        NonPortableStore(IPlaylistStore delegate) { this.delegate = delegate; }

        @Override public List<StoredPlaylist> playlists() throws IOException { return delegate.playlists(); }
        @Override public StoredPlaylist playlist(String url) throws IOException { return delegate.playlist(url); }
        @Override public void putPlaylist(StoredPlaylist playlist) throws IOException { delegate.putPlaylist(playlist); }
        @Override public void deletePlaylist(String url) throws IOException { delegate.deletePlaylist(url); }
        @Override public List<StoredTrack> tracks(String playlistUrl) throws IOException { return delegate.tracks(playlistUrl); }
        @Override public void putTrack(StoredTrack track) throws IOException { delegate.putTrack(track); }
        @Override public void deleteTrack(String key) throws IOException { delegate.deleteTrack(key); }
        @Override public StoredTrack downloaded(ProviderTrack track) throws IOException { return delegate.downloaded(track); }
        @Override public void close() { delegate.close(); }
    }

    private static final class MemoryRoot implements ILibraryRoot {
        final Map<String, String> csv = new HashMap<>();
        final Map<String, String> metadata = new HashMap<>();

        @Override public String id() { return "root"; }
        @Override public ITextFiles csvFiles() { return memoryFiles(csv); }
        @Override public Optional<String> readMetadata(String folder, String name) {
            return Optional.ofNullable(metadata.get(folder + "/" + name));
        }
        @Override public void writeMetadata(String folder, String name, String text) { metadata.put(folder + "/" + name, text); }
        @Override public void deleteMetadata(String folder, String name) { metadata.remove(folder + "/" + name); }
        @Override public String copyAudio(File source) { throw new UnsupportedOperationException(); }
        @Override public InputStream openAudio(String audioPath) { throw new UnsupportedOperationException(); }
        @Override public List<String> audioPaths() { return List.of(); }
        @Override public void addMissingCoverArt(String audioPath, byte[] coverArt, ICancellation cancellation) {
            throw new UnsupportedOperationException();
        }
        @Override public String existingPlaylist(String documentId, String filename) { return ""; }
        @Override public String writePlaylist(String filename, String text) { throw new UnsupportedOperationException(); }
    }

    private static final class MemoryState implements IStateStore {
        final Map<String, Object> values = new HashMap<>();

        @Override public String string(String key) { return values.get(key) instanceof String text ? text : null; }
        @SuppressWarnings("unchecked")
        @Override public Set<String> strings(String key) {
            return values.get(key) instanceof Set<?> set ? (Set<String>) set : Set.of();
        }
        @Override public boolean flag(String key) { return Boolean.TRUE.equals(values.get(key)); }
        @Override public IEditor edit() {
            Map<String, Object> changes = new HashMap<>();
            Set<String> removals = new HashSet<>();
            return new IEditor() {
                @Override public IEditor putString(String key, String value) { changes.put(key, value); return this; }
                @Override public IEditor putStrings(String key, Set<String> value) { changes.put(key, Set.copyOf(value)); return this; }
                @Override public IEditor putFlag(String key, boolean value) { changes.put(key, value); return this; }
                @Override public IEditor remove(String key) { removals.add(key); return this; }
                @Override public void commit() {
                    values.putAll(changes);
                    removals.forEach(values::remove);
                }
            };
        }
    }
}
