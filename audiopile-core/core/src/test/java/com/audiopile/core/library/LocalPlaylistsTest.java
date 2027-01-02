package com.audiopile.core.library;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.PlaylistDocument;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.store.CsvPlaylistStore;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
/** Verifies merging and renaming local playlists, and the remote playlists that follow them, without real files. */
public class LocalPlaylistsTest {
    private static final String URL = "https://open.spotify.com/playlist/AbC123";
    private static final String OTHER = "https://open.spotify.com/playlist/Other";

    @Test public void mergeKeepsTargetOrderAndMetadataThenAppendsNewSourcePathsOnce() throws Exception {
        Fixture fixture = new Fixture();
        PlaylistEntry existing = new PlaylistEntry("../Music/one.mp3", "One", "Artist", 123,
                "import-key", List.of("#CUSTOM:retained"));
        PlaylistEntry added = PlaylistEntry.fromPath("../Music/two.mp3");
        fixture.put("target", List.of(existing, existing));
        fixture.put("source", List.of(PlaylistEntry.fromPath("..\\Music\\ONE.mp3"), added, added));

        fixture.merge("source", "target");

        assertEquals(List.of(existing, existing, added), fixture.entries("target"));
        assertEquals(List.of("save:target", "delete:source"), fixture.operations);
        assertFalse(fixture.documents.containsKey("source"));
        assertEquals("target", fixture.localPlaylist(URL));
        assertEquals("elsewhere", fixture.localPlaylist(OTHER));
    }

    @Test public void mergeSkipsAnotherFileOfTheSameSongButKeepsAnotherArtistsSongWithItsTitle() throws Exception {
        Fixture fixture = new Fixture();
        fixture.put("target", List.of(
                new PlaylistEntry("../Music/old.m4a", "The Other Side", "Bruno Mars", 227),
                new PlaylistEntry("../Music/original.m4a", "In The End", "LINKIN PARK", 216)));
        fixture.put("source", List.of(
                new PlaylistEntry("../Music/new.m4a", "The Other Side (feat. B.o.B)", "Bruno Mars, CeeLo Green", 228),
                new PlaylistEntry("../Music/remix.m4a", "In The End (Remix)", "Tommee Profitt & Fleurie", 217)));

        fixture.merge("source", "target");

        assertEquals(List.of("../Music/old.m4a", "../Music/original.m4a", "../Music/remix.m4a"),
                fixture.entries("target").stream().map(PlaylistEntry::getPath).toList());
    }

    @Test public void remotePlaylistsAreFoundByLocalNameIgnoringLetterCase() throws Exception {
        Fixture fixture = new Fixture();
        fixture.put("ELSEWHERE", List.of());
        fixture.merge("ELSEWHERE", "target");
        assertEquals("target", fixture.localPlaylist(OTHER));
    }

    @Test public void aFailedSaveKeepsTheSourceAndItsRemotePlaylists() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failSave = true;
        assertThrows(FileFailure.class, () -> fixture.merge("source", "target"));
        assertEquals(List.of("save:target"), fixture.operations);
        assertEquals("source", fixture.localPlaylist(URL));
    }

    @Test public void aFailedStoreWriteMergesNothing() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failNextWrite = true;
        assertThrows(IOException.class, () -> fixture.merge("source", "target"));
        assertTrue(fixture.operations.isEmpty());
        assertEquals("source", fixture.localPlaylist(URL));
    }

    @Test public void aFailedDeletionKeepsBothAndARetryAddsNothingTwice() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failDelete = true;
        LibraryException failure = assertThrows(LibraryException.class, () -> fixture.merge("source", "target"));
        assertTrue(failure.getMessage().contains("Songs were merged"));
        assertTrue(fixture.documents.containsKey("source"));
        assertEquals("source", fixture.localPlaylist(URL));
        assertEquals(2, fixture.entries("target").size());

        fixture.failDelete = false;
        fixture.merge("source", "target");
        assertEquals(2, fixture.entries("target").size());
        assertEquals("target", fixture.localPlaylist(URL));
    }

    @Test public void theSamePlaylistUnderAnotherUriIsNeverMergedIntoItself() {
        Fixture fixture = new Fixture();
        fixture.documents.put("alias", fixture.documents.get("target"));
        assertThrows(LibraryException.class, () -> fixture.merge("alias", "target"));
        assertTrue(fixture.operations.isEmpty());
    }

    @Test public void remotePlaylistsFollowARenameWhichIsUndoneWhenTheyCannotBeSaved() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failNextWrite = true;
        assertThrows(IOException.class, () -> fixture.renameLocal("source", "New name"));
        assertEquals(List.of("rename:source:New name", "rename:New name:source"), fixture.operations);
        assertEquals("source", fixture.localPlaylist(URL));

        assertEquals("New name", fixture.renameLocal("source", "New name").getName());
        assertEquals("New name", fixture.localPlaylist(URL));
        assertEquals("elsewhere", fixture.localPlaylist(OTHER));
    }

    /** A host file failure that is neither an {@link IOException} nor a {@link LibraryException}. */
    private static final class FileFailure extends Exception { }

    /** Playlist files and Store text in memory; every playlist uses its name as URI. */
    private static final class Fixture implements LocalPlaylists.IFiles<FileFailure>, ITextFiles {
        final Map<String, PlaylistDocument> documents = new HashMap<>();
        final Map<String, String> disk = new HashMap<>();
        final List<String> operations = new ArrayList<>();
        boolean failSave;
        boolean failDelete;
        boolean failNextWrite;

        Fixture() {
            put("source", List.of(PlaylistEntry.fromPath("../Music/source.mp3")));
            put("target", List.of(PlaylistEntry.fromPath("../Music/target.mp3")));
            try (IPlaylistStore store = new CsvPlaylistStore(this)) {
                store.putPlaylist(new StoredPlaylist(URL, "Remote", true, 1, 0).withLocalPlaylist("source"));
                store.putPlaylist(new StoredPlaylist(OTHER, "Remote", true, 1, 0).withLocalPlaylist("elsewhere"));
            } catch (IOException exception) {
                throw new AssertionError(exception);
            }
        }

        void put(String name, List<PlaylistEntry> entries) {
            documents.put(name, new PlaylistDocument(name, name, entries));
        }

        List<PlaylistEntry> entries(String name) { return documents.get(name).getEntries(); }

        void merge(String source, String target) throws Exception {
            try (IPlaylistStore store = new CsvPlaylistStore(this)) {
                new LocalPlaylists<>(store, this).merge(source, target);
            }
        }

        PlaylistDocument renameLocal(String name, String newName) throws Exception {
            try (IPlaylistStore store = new CsvPlaylistStore(this)) {
                return new LocalPlaylists<>(store, this).rename(name, newName);
            }
        }

        /** Reads the Store again, so only what was written counts. */
        String localPlaylist(String url) throws IOException {
            try (IPlaylistStore store = new CsvPlaylistStore(this)) {
                return store.playlist(url).localPlaylist();
            }
        }

        @Override public PlaylistDocument load(String uri) { return documents.get(uri); }

        @Override public void save(PlaylistDocument playlist, List<PlaylistEntry> entries) throws FileFailure {
            operations.add("save:" + playlist.getName());
            if (failSave) throw new FileFailure();
            put(playlist.getName(), entries);
        }

        @Override public void delete(PlaylistDocument playlist) throws FileFailure {
            operations.add("delete:" + playlist.getName());
            if (failDelete) throw new FileFailure();
            documents.remove(playlist.getName());
        }

        @Override public PlaylistDocument rename(String uri, String name) {
            operations.add("rename:" + uri + ":" + name);
            put(name, documents.remove(uri).getEntries());
            return documents.get(name);
        }

        @Override public String read(String name) { return disk.getOrDefault(name, ""); }

        @Override public void write(String name, String text) throws IOException {
            if (failNextWrite) {
                failNextWrite = false;
                throw new IOException("Full disk");
            }
            disk.put(name, text);
        }
    }
}
