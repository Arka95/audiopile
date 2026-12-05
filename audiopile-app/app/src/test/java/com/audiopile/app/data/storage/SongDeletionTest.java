package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistDocument;
import com.audiopile.app.data.model.PlaylistEntry;

import org.junit.Test;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/** Covers all-playlist deletion and compensation without touching real user media. */
public final class SongDeletionTest {
    private static final String TARGET = "../Music/Song.mp3";
    private static final PlaylistEntry KEEP = PlaylistEntry.fromPath("../Music/Other.mp3");

    @Test public void removesAllOccurrencesFromEveryPlaylistBeforeDeletingFile() throws Exception {
        FakeStorage storage = new FakeStorage();
        SongDeletion.delete(storage, TARGET);
        assertEquals(List.of(KEEP), storage.entries.get("first"));
        assertEquals(List.of(), storage.entries.get("second"));
        assertEquals(List.of(KEEP), storage.entries.get("untouched"));
        assertEquals(List.of("first", "second", "checkpoints", "delete"), storage.operations);
        assertFalse(storage.fileExists);
    }

    @Test public void playlistWriteFailureKeepsAudioAndRestoresPriorMemberships() {
        FakeStorage storage = new FakeStorage();
        var original = new LinkedHashMap<>(storage.entries);
        storage.failPlaylist = "second";
        assertThrows(StorageException.class, () -> SongDeletion.delete(storage, TARGET));
        assertEquals(original, storage.entries);
        assertTrue(storage.fileExists);
        assertFalse(storage.checkpointsCleared);
        assertFalse(storage.operations.contains("delete"));
    }

    @Test public void metadataFailureRestoresPlaylistsWithoutDeletingAudio() {
        FakeStorage storage = new FakeStorage();
        var original = new LinkedHashMap<>(storage.entries);
        storage.failMetadata = true;
        assertThrows(StorageException.class, () -> SongDeletion.delete(storage, TARGET));
        assertEquals(original, storage.entries);
        assertTrue(storage.fileExists);
        assertFalse(storage.checkpointsCleared);
    }

    @Test public void refusedFileDeletionRestoresMembershipAndDownloadCheckpoints() {
        FakeStorage storage = new FakeStorage();
        var original = new LinkedHashMap<>(storage.entries);
        storage.failDelete = true;
        assertThrows(StorageException.class, () -> SongDeletion.delete(storage, TARGET));
        assertEquals(original, storage.entries);
        assertTrue(storage.fileExists);
        assertFalse(storage.checkpointsCleared);
    }

    @Test public void rollbackRestoresPlaylistAndOccurrenceDirectives() throws Exception {
        M3uCodec codec = new M3uCodec();
        String original = "#EXTM3U\n#PLAYLIST:Keep\n#EXTINF:10,Song\n#CUSTOM:track\n"
                + TARGET + "\n#trailing comment\n";
        class TextStorage implements SongDeletion.Storage {
            String text = original;
            public List<PlaylistDocument> playlists() throws StorageException {
                try {
                    return List.of(new PlaylistDocument("Keep", "playlist",
                            codec.readDocument(new StringReader(text)).entries()));
                } catch (java.io.IOException failure) {
                    throw new StorageException("Read failed", failure);
                }
            }
            public String writePlaylist(String uri, List<PlaylistEntry> entries) throws StorageException {
                try {
                    M3uCodec.Document document = codec.readDocument(new StringReader(text));
                    StringWriter output = new StringWriter();
                    codec.writeDocument(output, document.withEntries(entries));
                    text = output.toString();
                    return uri;
                } catch (java.io.IOException failure) {
                    throw new StorageException("Write failed", failure);
                }
            }
            public void clearCheckpoints() {}
            public void restoreCheckpoints() {}
            public void deleteFile() throws StorageException { throw new StorageException("Refused"); }
        }
        TextStorage storage = new TextStorage();
        assertThrows(StorageException.class, () -> SongDeletion.delete(storage, TARGET));
        M3uCodec.Document restored = codec.readDocument(new StringReader(storage.text));
        assertEquals(TARGET, restored.entries().get(0).getPath());
        assertTrue(restored.entries().get(0).getM3uDirectives().contains("#CUSTOM:track"));
        assertTrue(storage.text.contains("#PLAYLIST:Keep"));
        assertTrue(storage.text.contains("#trailing comment"));
    }

    @Test public void trackerRemovalPreservesOtherFilesAndAdditionalMetadata() throws Exception {
        String text = """
                [{"path":"Song.mp3","song":{"song_id":"a"}},
                 {"path":"song.MP3","song":{"song_id":"b"}},
                 {"path":"Other.mp3","song":{"song_id":"c"},"extra":"kept"}]
                """;
        var records = new org.json.JSONArray(PortableAudioIndex.withoutPath(text, TARGET));
        assertEquals(1, records.length());
        assertEquals("Other.mp3", records.getJSONObject(0).getString("path"));
        assertEquals("kept", records.getJSONObject(0).getString("extra"));
    }

    @Test public void deletedFileIdentitiesRemainAvailableForBlacklistingWithoutCatalogMembership() throws Exception {
        String text = """
                [{"path":"Song.mp3","song":{"song_id":"a","title":"First"}},
                 {"path":"song.MP3","song":{"song_id":"b","title":"Second"}},
                 {"path":"Other.mp3","song":{"song_id":"c","title":"Other"}}]
                """;
        assertEquals(List.of("a", "b"), PortableAudioIndex.tracksAtPath(text, TARGET).stream()
                .map(com.audiopile.app.importing.RemoteTrack::songId).toList());
    }

    private static final class FakeStorage implements SongDeletion.Storage {
        final Map<String, List<PlaylistEntry>> entries = new LinkedHashMap<>();
        final List<String> operations = new ArrayList<>();
        boolean fileExists = true;
        boolean checkpointsCleared;
        boolean failMetadata;
        boolean failDelete;
        String failPlaylist;

        FakeStorage() {
            entries.put("first", List.of(PlaylistEntry.fromPath(TARGET), KEEP,
                    PlaylistEntry.fromPath("..\\music\\SONG.mp3")));
            entries.put("second", List.of(PlaylistEntry.fromPath(TARGET)));
            entries.put("untouched", List.of(KEEP));
        }

        public List<PlaylistDocument> playlists() {
            return entries.entrySet().stream()
                    .map(entry -> new PlaylistDocument(entry.getKey(), entry.getKey(), entry.getValue())).toList();
        }
        public String writePlaylist(String uri, List<PlaylistEntry> updated) throws StorageException {
            if (uri.equals(failPlaylist)) {
                failPlaylist = null;
                throw new StorageException("Provider refused the write");
            }
            operations.add(uri);
            entries.put(uri, updated);
            return uri;
        }
        public void clearCheckpoints() throws StorageException {
            checkpointsCleared = true;
            operations.add("checkpoints");
            if (failMetadata) throw new StorageException("Metadata export failed");
        }
        public void restoreCheckpoints() { checkpointsCleared = false; }
        public void deleteFile() throws StorageException {
            if (failDelete) throw new StorageException("Provider refused deletion");
            assertTrue(checkpointsCleared);
            fileExists = false;
            operations.add("delete");
        }
    }
}
