package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** Verifies merge direction, occurrence preservation and safe failure ordering without real files. */
public class PlaylistMergeTest {
    @Test public void keepsTargetOrderAndMetadataThenAppendsNewSourcePaths() throws Exception {
        Fixture files = new Fixture();
        PlaylistEntry existing = new PlaylistEntry("../Music/one.mp3", "One", "Artist", 123,
                "import-key", List.of("#CUSTOM:retained"));
        PlaylistEntry added = PlaylistEntry.fromPath("../Music/two.mp3");
        files.put("target", List.of(existing, existing));
        files.put("source", List.of(PlaylistEntry.fromPath("..\\Music\\ONE.mp3"), added, added));

        PlaylistMerge.merge(files, "source", "target");

        assertEquals(List.of(existing, existing, added), files.documents.get("target").getEntries());
        assertEquals("target", files.documents.get("target").getName());
        assertFalse(files.documents.containsKey("source"));
        assertEquals(List.of("save:target", "delete:source"), files.operations);
    }

    @Test public void saveFailureNeverDeletesSource() {
        Fixture files = new Fixture();
        files.failSave = true;
        assertThrows(StorageException.class, () -> PlaylistMerge.merge(files, "source", "target"));
        assertTrue(files.documents.containsKey("source"));
        assertEquals(1, files.documents.get("target").getEntries().size());
        assertEquals(List.of("save:target"), files.operations);
    }

    @Test public void deleteFailureKeepsBothAndRetryDoesNotDuplicateSongs() throws Exception {
        Fixture files = new Fixture();
        files.failDelete = true;
        StorageException failure = assertThrows(StorageException.class,
                () -> PlaylistMerge.merge(files, "source", "target"));
        assertTrue(failure.getMessage().contains("Songs were merged"));
        assertTrue(files.documents.containsKey("source"));
        assertEquals(2, files.documents.get("target").getEntries().size());

        files.failDelete = false;
        PlaylistMerge.merge(files, "source", "target");
        assertEquals(2, files.documents.get("target").getEntries().size());
        assertFalse(files.documents.containsKey("source"));
    }

    @Test public void sameResolvedDocumentAndMissingSourceNeverWriteOrDelete() {
        Fixture files = new Fixture();
        files.documents.put("alias", files.documents.get("target"));
        assertThrows(StorageException.class, () -> PlaylistMerge.merge(files, "alias", "target"));
        assertThrows(StorageException.class, () -> PlaylistMerge.merge(files, "missing", "target"));
        assertTrue(files.operations.isEmpty());
    }

    @Test public void emptySourceCanBeMergedWithoutRemovingTargetOccurrences() throws Exception {
        Fixture files = new Fixture();
        files.put("source", List.of());
        List<PlaylistEntry> original = files.documents.get("target").getEntries();
        PlaylistMerge.merge(files, "source", "target");
        assertEquals(original, files.documents.get("target").getEntries());
        assertFalse(files.documents.containsKey("source"));
    }

    private static final class Fixture implements PlaylistMerge.Files {
        final Map<String, PlaylistDocument> documents = new HashMap<>();
        final List<String> operations = new ArrayList<>();
        boolean failSave;
        boolean failDelete;

        Fixture() {
            put("source", List.of(PlaylistEntry.fromPath("../Music/source.mp3")));
            put("target", List.of(PlaylistEntry.fromPath("../Music/target.mp3")));
        }

        void put(String uri, List<PlaylistEntry> entries) {
            documents.put(uri, new PlaylistDocument(uri, uri, entries));
        }

        @Override public PlaylistDocument load(String uri) throws StorageException {
            if (!documents.containsKey(uri)) throw new StorageException("Missing playlist");
            return documents.get(uri);
        }

        @Override public void save(PlaylistDocument target, List<PlaylistEntry> entries) throws StorageException {
            operations.add("save:" + target.getDocumentUri());
            if (failSave) throw new StorageException("Write failed");
            put(target.getDocumentUri(), entries);
        }

        @Override public void delete(PlaylistDocument source) throws StorageException {
            String uri = source.getDocumentUri();
            operations.add("delete:" + uri);
            if (failDelete) throw new StorageException("Delete failed");
            documents.remove(uri);
        }
    }
}
