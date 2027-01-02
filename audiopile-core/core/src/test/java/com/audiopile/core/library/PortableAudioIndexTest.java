package com.audiopile.core.library;

import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;
/** In-memory tracker migration tests isolate SAF, real audio and filesystem effects. */
public class PortableAudioIndexTest {
    @Test public void migratesLegacyRecordsAndKeepsPathsRelativeToMusic() throws Exception {
        MemoryStorage files = new MemoryStorage();
        files.legacy = records(record("Artist/First.mp3", "A", "First"));
        PortableAudioIndex index = new PortableAudioIndex(files);
        assertNull(files.legacy);
        assertEquals("Artist/First.mp3", index.find(track("A")).path());
        assertEquals("youtube", index.find(track("A")).youtubeUrl());
        assertEquals(185, index.find(track("A")).track().durationSeconds());
        index.remember(track("B"), "../Music/Second.mp3", "second-url");
        JSONArray saved = new JSONArray(files.current);
        assertEquals(2, saved.length());
        assertEquals("Artist/First.mp3", saved.getJSONObject(0).getString("path"));
        assertNull(files.legacy);
    }

    @Test public void mergesBothLocationsWithCurrentEntriesWinningPathConflicts() throws Exception {
        MemoryStorage files = new MemoryStorage();
        files.legacy = records(record("Shared.mp3", "OLD", "Old"), record("Legacy.mp3", "L", "Legacy"));
        files.current = records(record("Shared.mp3", "NEW", "New"), record("Current.mp3", "C", "Current"));
        PortableAudioIndex index = new PortableAudioIndex(files);
        assertNull(index.find(track("OLD")));
        assertEquals("Shared.mp3", index.find(track("NEW")).path());
        assertEquals("Legacy.mp3", index.find(track("L")).path());
        assertEquals("Current.mp3", index.find(track("C")).path());
        assertEquals(3, new JSONArray(files.current).length());
        assertNull(files.legacy);
    }

    @Test public void failedOrUnverifiedCopiesNeverDeleteTheLegacyTracker() throws Exception {
        for (boolean corrupt : new boolean[] {false, true}) {
            MemoryStorage files = new MemoryStorage();
            String original = records(record("First.mp3", "A", "First"));
            files.legacy = original;
            files.failWrite = !corrupt;
            files.corruptWrite = corrupt;
            assertThrows(IOException.class, () -> new PortableAudioIndex(files));
            assertEquals(original, files.legacy);
            assertEquals(0, files.deletions);
            assertEquals(0, files.discoveries);
        }
    }

    @Test public void interruptedLegacyCleanupCanBeRetriedWithoutLosingRecords() throws Exception {
        MemoryStorage files = new MemoryStorage();
        files.legacy = records(record("First.mp3", "A", "First"));
        files.failDelete = true;
        assertThrows(IOException.class, () -> new PortableAudioIndex(files));
        assertNotNull(files.legacy);
        assertNotNull(files.current);
        files.failDelete = false;
        PortableAudioIndex recovered = new PortableAudioIndex(files);
        assertEquals("First.mp3", recovered.find(track("A")).path());
        assertEquals(1, new JSONArray(files.current).length());
        assertNull(files.legacy);
    }

    @Test public void malformedAndUnsafeTrackersArePreservedWithoutRescanning() throws Exception {
        for (String invalid : List.of("", "invalid JSON", records(record("../outside.mp3", "A", "First")))) {
            MemoryStorage files = new MemoryStorage();
            files.legacy = invalid;
            assertThrows(IOException.class, () -> new PortableAudioIndex(files));
            assertEquals(invalid, files.legacy);
            assertNull(files.current);
            assertEquals(0, files.deletions);
            assertEquals(0, files.discoveries);
        }
        MemoryStorage files = new MemoryStorage();
        files.legacy = records(record("First.mp3", "A", "First"));
        files.current = "invalid JSON";
        assertThrows(IOException.class, () -> new PortableAudioIndex(files));
        assertNotNull(files.legacy);
        assertEquals("invalid JSON", files.current);
    }

    @Test public void audioMissingFromAnExistingTrackerIsFoundByItsTrackIdAndSavedOnce() throws Exception {
        MemoryStorage files = new MemoryStorage();
        files.current = records(record("First.mp3", "A", "First"));
        files.library = List.of(audio("FIRST.mp3", "WRONG"), audio("Copied.mp3", "COPIED"));
        PortableAudioIndex index = new PortableAudioIndex(files);
        assertEquals("Copied.mp3", index.find(track("copied")).path());
        assertEquals("First.mp3", index.find(track("A")).path());
        assertNull(index.find(track("WRONG")));
        new PortableAudioIndex(files);
        assertEquals(1, files.writes);
        assertEquals(2, new JSONArray(files.current).length());
    }

    @Test public void absentTrackersSeedOnlyTheNewLocation() throws Exception {
        MemoryStorage files = new MemoryStorage();
        files.library = List.of(audio("Discovered.mp3", "DISCOVERED"));
        PortableAudioIndex index = new PortableAudioIndex(files);
        assertEquals("Discovered.mp3", index.find(track("DISCOVERED")).path());
        assertEquals(1, new JSONArray(files.current).length());
        assertNull(files.legacy);
    }

    @Test public void deletionRemovesEveryRecordOfTheFileAndKeepsOtherRecordsWithTheirExtraFields() throws Exception {
        String text = """
                [{"path":"Song.mp3","song":{"song_id":"a"}},
                 {"path":"song.MP3","song":{"song_id":"b"}},
                 {"path":"Other.mp3","song":{"song_id":"c"},"extra":"kept"}]
                """;
        JSONArray records = new JSONArray(PortableAudioIndex.withoutPath(text, "../Music/Song.mp3"));
        assertEquals(1, records.length());
        assertEquals("Other.mp3", records.getJSONObject(0).getString("path"));
        assertEquals("kept", records.getJSONObject(0).getString("extra"));
        assertThrows(IOException.class, () -> PortableAudioIndex.withoutPath(text, "../Other/Song.mp3"));
        assertThrows(IOException.class, () -> PortableAudioIndex.withoutPath(text, "../Music/../Song.mp3"));
    }

    @Test public void identitiesOfADeletedFileAreRecoveredFromEveryMatchingRecord() throws Exception {
        String text = """
                [{"path":"Song.mp3","song":{"song_id":"a","title":"First"}},
                 {"path":"song.MP3","song":{"song_id":"b","title":"Second"}},
                 {"path":"Other.mp3","song":{"song_id":"c","title":"Other"}}]
                """;
        assertEquals(List.of("a", "b"), PortableAudioIndex.tracksAtPath(text, "../Music/Song.mp3").stream()
                .map(ProviderTrack::trackId).toList());
        assertThrows(IOException.class, () -> PortableAudioIndex.tracksAtPath("not json", "../Music/Song.mp3"));
    }

    private static ProviderTrack track(String id) {
        return new ProviderTrack(id, "Title", "Artist", "Album", 1, 185, "");
    }

    private static PortableAudioIndex.Cached audio(String path, String id) {
        return new PortableAudioIndex.Cached(track(id), path, "youtube");
    }

    private static JSONObject record(String path, String id, String title) throws Exception {
        return new JSONObject().put("path", path).put("song", new JSONObject().put("song_id", id)
                .put("title", title).put("artist", "Artist").put("album", "Album")
                .put("youtube_url", "youtube").put("duration_seconds", 185));
    }

    private static String records(JSONObject... records) throws Exception {
        return new JSONArray(records).toString();
    }

    private static final class MemoryStorage implements PortableAudioIndex.IStorage {
        String current;
        String legacy;
        List<PortableAudioIndex.Cached> library = List.of();
        int discoveries;
        int writes;
        int deletions;
        boolean failWrite;
        boolean corruptWrite;
        boolean failDelete;
        public Optional<String> readCurrent() { return Optional.ofNullable(current); }
        public Optional<String> readLegacy() { return Optional.ofNullable(legacy); }
        public void writeCurrent(String text) throws IOException {
            if (failWrite) throw new IOException("Write failed");
            writes++;
            current = corruptWrite ? "corrupted" : text;
        }
        public void deleteLegacy() throws IOException {
            if (failDelete) throw new IOException("Delete failed");
            deletions++;
            legacy = null;
        }
        public List<PortableAudioIndex.Cached> discover(Set<String> known) {
            discoveries++;
            return library.stream().filter(audio -> !known.contains(audio.path().toLowerCase(Locale.ROOT))).toList();
        }
    }
}
