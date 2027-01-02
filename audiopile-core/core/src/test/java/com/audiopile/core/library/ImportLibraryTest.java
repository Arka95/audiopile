package com.audiopile.core.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.IAudioEdit;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.ITextEdit;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.store.CsvPlaylistStore;
import java.io.File;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.Test;
/** Finalizing an import reconciles the audio index and leaves the CSV Store files, which the Store writes itself, alone. */
public class ImportLibraryTest {
    private static final String URL = "https://example.com/playlist";

    @Test public void reconcilingTheAudioIndexIsTimedAndWritesNoStoreFiles() throws Exception {
        MemoryRoot root = new MemoryRoot();
        ImportMetrics metrics = new ImportMetrics("run");
        ImportLibrary library = new ImportLibrary(root, new Object(), metrics);

        try (CsvPlaylistStore store = new CsvPlaylistStore(root.csvFiles())) {
            store.putPlaylist(new StoredPlaylist(URL, "Playlist", false, -1, 0));
            String playlistsFile = root.csv.get(CsvPlaylistStore.PLAYLIST_FILE);

            library.reconcileAudioIndex(store);

            assertEquals(playlistsFile, root.csv.get(CsvPlaylistStore.PLAYLIST_FILE));
            assertFalse(root.csv.containsKey(CsvPlaylistStore.TRACK_FILE));
        }

        assertTrue(metrics.snapshot().stages().containsKey("tracker_reconcile"));
    }

    private static ITextFiles memoryFiles(Map<String, String> files) {
        return new ITextFiles() {
            @Override public String read(String name) { return files.getOrDefault(name, ""); }
            @Override public void write(String name, String text) { files.put(name, text); }
        };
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
        @Override public boolean rewriteAudio(String audioPath, IAudioEdit edit, ICancellation cancellation) {
            throw new UnsupportedOperationException();
        }
        @Override public boolean editPlaylist(String filename, ITextEdit edit) { return false; }
        @Override public void writePlaylist(String filename, String text) { throw new UnsupportedOperationException(); }
    }
}
