package com.audiopile.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ISqlDatabase;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.PlaylistStores;
import com.audiopile.core.store.StoreHost;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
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

    @Test public void stateSurvivesReopeningTheFile() throws Exception {
        Path file = folder.getRoot().toPath().resolve("state.properties");
        new FileStateStore(file).edit().putString("a", "1").putFlag("b", true)
                .putStrings("c", Set.of("x", "y")).commit();

        FileStateStore reopened = new FileStateStore(file);

        assertEquals("1", reopened.string("a"));
        assertTrue(reopened.flag("b"));
        assertEquals(Set.of("x", "y"), reopened.strings("c"));
        reopened.edit().remove("a").commit();
        assertEquals(null, new FileStateStore(file).string("a"));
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

    @Test public void sqliteStoreKeepsPlaylistsAndTracksAcrossReopeningAndExportsPortableCsv() throws Exception {
        String url = "https://music.youtube.com/playlist?list=PL123";
        StoreHost host = storeHost();
        ProviderTrack provider = new ProviderTrack("track-id", "Track Title", "Artist", "Album", 1, 180, "");
        try (IPlaylistStore store = PlaylistStores.open(host, PlaylistStores.Backend.SQLITE)) {
            store.putPlaylist(new StoredPlaylist(url, "Playlist", "", true, 1, 0));
            store.putTrack(StoredTrack.pending("track-key", url, provider));
        }

        try (IPlaylistStore reopened = PlaylistStores.open(host, PlaylistStores.Backend.SQLITE)) {
            assertEquals("Playlist", reopened.playlist(url).name());
            assertEquals(1, reopened.tracks(url).size());
            assertEquals("Track Title", reopened.tracks(url).get(0).track().title());

            PlaylistStores.exportPortable(reopened, host.root(), host.exportState());
        }

        try (IPlaylistStore portable = PlaylistStores.open(host, PlaylistStores.Backend.CSV)) {
            assertEquals("Playlist", portable.playlist(url).name());
            assertEquals("Track Title", portable.tracks(url).get(0).track().title());
        }
    }

    private StoreHost storeHost() throws IOException {
        Path base = folder.getRoot().toPath();
        return new StoreHost(new DirectoryLibraryRoot(base.resolve("library")),
                new JdbcStoreDatabases(base.resolve("databases")), new FileStateStore(base.resolve("state.properties")));
    }
}

