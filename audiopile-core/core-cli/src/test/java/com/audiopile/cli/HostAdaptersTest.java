package com.audiopile.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ISqlDatabase;
import com.audiopile.core.library.ImportLibrary;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class HostAdaptersTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void failedTransactionRollsBackIncludingNestedWork() throws Exception {
        try (ISqlDatabase database = new JdbcStoreDatabases(folder.getRoot().toPath()).open("test.db")) {
            database.update("CREATE TABLE items (name TEXT)");
            try {
                database.inTransaction(() -> {
                    database.update("INSERT INTO items VALUES (?)", "outer");
                    database.inTransaction(() -> database.update("INSERT INTO items VALUES (?)", "inner"));
                    throw new IOException("stop");
                });
            } catch (IOException expected) {
                assertEquals("stop", expected.getMessage());
            }
            assertTrue(database.query("SELECT name FROM items").isEmpty());

            database.inTransaction(() -> database.update("INSERT INTO items VALUES (?)", "kept"));
            assertEquals("kept", database.query("SELECT name FROM items").get(0).get("name"));
        }
    }

    @Test public void copiedAudioGetsAnAudioPathAndANewNameWhenTaken() throws Exception {
        DirectoryLibraryRoot root = new DirectoryLibraryRoot(folder.getRoot().toPath().resolve("library"));
        File source = folder.newFile("Song.m4a");
        Files.write(source.toPath(), new byte[]{1, 2, 3});

        String first = root.copyAudio(source);
        String second = root.copyAudio(source);

        assertEquals("../Music/Song.m4a", first);
        assertTrue(second.startsWith("../Music/Song ["));
        assertEquals(List.of(first, second).stream().sorted().toList(), root.audioPaths().stream().sorted().toList());
        assertEquals(3, root.openAudio(first).readAllBytes().length);
    }

    @Test public void newSongsGoToTheEndOfTheChosenLocalPlaylistAndNowhereElse() throws Exception {
        Path library = folder.getRoot().toPath().resolve("library");
        Path playlists = Files.createDirectories(library.resolve("Playlists"));
        String chill = "#EXTM3U\n#NOTE mine\n#EXTINF:10,A - Two\n../Music/Two.m4a\n#EXTINF:10,A - One\n../Music/One.m4a\n";
        Files.writeString(playlists.resolve("Chill.m3u8"), chill);
        Files.writeString(playlists.resolve("Gym.m3u"), "#EXTM3U\n");
        ImportLibrary files = new ImportLibrary(new DirectoryLibraryRoot(library), new Object(), new ImportMetrics("run"));
        StoredPlaylist gym = new StoredPlaylist("https://example.com/gym", "Gym", true, 3, 0);
        StoredTrack present = downloaded("One");
        StoredTrack removed = downloaded("Removed").markPublished();

        assertTrue(files.append(gym.withLocalPlaylist("Chill"), List.of(present, removed)));
        assertEquals(chill, Files.readString(playlists.resolve("Chill.m3u8")));
        files.append(gym.withLocalPlaylist("Chill"), List.of(present, removed, downloaded("New")));

        List<String> lines = Files.readAllLines(playlists.resolve("Chill.m3u8"));
        assertEquals(List.of("../Music/Two.m4a", "../Music/One.m4a", "../Music/New.m4a"),
                lines.stream().filter(line -> !line.startsWith("#")).toList());
        assertTrue(lines.contains("#NOTE mine"));
        assertEquals("#EXTM3U\n", Files.readString(playlists.resolve("Gym.m3u")));
        StoredPlaylist deleted = gym.withLocalPlaylist("Deleted");
        assertFalse(files.append(deleted, List.of(removed, downloaded("New"))));
        files.publish(deleted, List.of(removed, downloaded("New")));
        files.publish(deleted, List.of(downloaded("Other")));
        assertEquals(List.of("../Music/Removed.m4a", "../Music/New.m4a", "../Music/Other.m4a"), Files.readAllLines(
                playlists.resolve("Deleted.m3u")).stream().filter(line -> !line.startsWith("#")).toList());
    }

    /** A song of the remote playlist whose audio was just saved. */
    private static StoredTrack downloaded(String name) {
        return StoredTrack.pending(name, "https://example.com/gym", new ProviderTrack(name, name, "A", "", 1, 10, ""))
                .completed("link", "../Music/" + name + ".m4a");
    }

    @Test public void rootIdStaysTheSameWhenTheFolderIsCreatedLater() throws Exception {
        Path library = folder.getRoot().toPath().resolve("library");
        DirectoryLibraryRoot root = new DirectoryLibraryRoot(library);
        String before = root.id();

        Files.createDirectories(library);

        assertEquals(before, root.id());
        assertTrue(root.id().endsWith("/"));
    }

    @Test(expected = IOException.class) public void audioPathsCannotEscapeTheMusicFolder() throws Exception {
        new DirectoryLibraryRoot(folder.getRoot().toPath()).openAudio("../Music/../data/secret.m4a");
    }

    @Test public void csvStoreKeepsPlaylistsAndTracksAcrossReopeningTheDirectoryLibrary() throws Exception {
        String url = "https://music.youtube.com/playlist?list=PL123";
        DirectoryLibraryRoot root = new DirectoryLibraryRoot(folder.getRoot().toPath().resolve("library"));
        ProviderTrack provider = new ProviderTrack("track-id", "Track Title", "Artist", "Album", 1, 180, "");
        try (IPlaylistStore store = new CsvPlaylistStore(root.csvFiles())) {
            store.putPlaylist(new StoredPlaylist(url, "Playlist", true, 1, 0));
            store.putTrack(StoredTrack.pending("track-key", url, provider));
        }

        try (IPlaylistStore reopened = new CsvPlaylistStore(root.csvFiles())) {
            assertEquals("Playlist", reopened.playlist(url).name());
            assertEquals("Track Title", reopened.tracks(url).get(0).track().title());
        }
    }
}

