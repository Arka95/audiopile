package com.audiopile.app.data.storage;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CsvCatalogStore;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.data.model.PlaylistDocument;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.Assert.*;

/** Exercises selected-view deletion, source resolution and queue guards with offline storage ports. */
public class PlaylistActionsTest {
    private static final String URL = "https://open.spotify.com/playlist/AbC123";
    private static final String OTHER = "https://open.spotify.com/playlist/Other";
    private static final String DOCUMENT = "content://library/Playlists/One.m3u";
    private static final PlaylistActions.Target LOCAL = new PlaylistActions.Target(DOCUMENT, false);
    private static final PlaylistActions.Target REMOTE = new PlaylistActions.Target(URL, true);

    @Test public void onlyRemotePlaylistsCanQueueSyncEvenWhenLocalDocumentsAreLinked() throws Exception {
        Fixture fixture = new Fixture();
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.SYNC, LOCAL));
        assertEquals(PlaylistActions.Outcome.SYNC_QUEUED,
                fixture.actions.perform(PlaylistActions.Action.SYNC, REMOTE));
        assertEquals(List.of(URL), fixture.queued);
        assertTrue(fixture.deletedFiles.isEmpty());
    }

    @Test public void syncDoesNotDuplicateAnyQueuedOrRunningImportOfTheSource() throws Exception {
        Fixture fixture = new Fixture();
        fixture.active.add(URL);
        assertEquals(PlaylistActions.Outcome.SYNC_ALREADY_ACTIVE,
                fixture.actions.perform(PlaylistActions.Action.SYNC, REMOTE));
        assertTrue(fixture.queued.isEmpty());
    }

    @Test public void pastedCatalogLinkSyncsTheMatchingSource() throws Exception {
        Fixture fixture = new Fixture();
        assertEquals(PlaylistActions.Outcome.SYNC_QUEUED, fixture.actions.addOrSync(List.of(new PlaylistLink(URL))));
        assertEquals(List.of(URL), fixture.queued);
    }

    @Test public void pastedNewLinkQueuesDownloadWithoutRepeatingAnActiveSource() throws Exception {
        Fixture fixture = new Fixture();
        fixture.active.add(URL);
        String newUrl = "https://open.spotify.com/playlist/New";
        var existing = new PlaylistLink(URL);
        var newPlaylist = new PlaylistLink(newUrl);
        assertEquals(PlaylistActions.Outcome.SYNC_ALREADY_ACTIVE, fixture.actions.addOrSync(List.of(existing)));
        assertEquals(PlaylistActions.Outcome.DOWNLOAD_QUEUED,
                fixture.actions.addOrSync(List.of(existing, newPlaylist, newPlaylist)));
        assertEquals(List.of(newUrl), fixture.queued);
    }

    @Test public void unlinkedLocalAndDeletedRemoteSourcesCannotBeQueued() throws Exception {
        Fixture fixture = new Fixture();
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.SYNC,
                new PlaylistActions.Target("content://library/Manual.m3u", false)));
        fixture.actions.perform(PlaylistActions.Action.DELETE, REMOTE);
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.SYNC, LOCAL));
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.SYNC, REMOTE));
        assertTrue(fixture.queued.isEmpty());
    }

    @Test public void localDeletionKeepsTheRemoteCatalogAndSongCheckpoints() throws Exception {
        Fixture fixture = new Fixture();
        assertEquals(PlaylistActions.Outcome.DELETED,
                fixture.actions.perform(PlaylistActions.Action.DELETE, LOCAL));
        assertEquals(List.of(DOCUMENT), fixture.deletedFiles);
        try (CatalogStore store = fixture.open()) {
            assertNotNull(store.playlist(URL));
            assertEquals("../Music/shared.m4a", store.songs(URL).get(0).localPath());
        }
        assertEquals(0, fixture.exports);
    }

    @Test public void remoteDeletionKeepsLocalDocumentsAndOtherPlaylistOccurrences() throws Exception {
        Fixture fixture = new Fixture();
        fixture.actions.perform(PlaylistActions.Action.DELETE, REMOTE);
        try (CatalogStore store = fixture.open()) {
            assertNull(store.playlist(URL));
            assertTrue(store.songs(URL).isEmpty());
            assertNotNull(store.playlist(OTHER));
            assertEquals("../Music/shared.m4a", store.songs(OTHER).get(0).localPath());
        }
        assertTrue(fixture.deletedFiles.isEmpty());
        assertEquals(1, fixture.exports);
    }

    @Test public void queuedDownloadsAndHeldLibraryLocksPreventDeletion() throws Exception {
        Fixture fixture = new Fixture();
        fixture.active.add(OTHER);
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.DELETE, LOCAL));
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.DELETE, REMOTE));
        assertFalse(fixture.lock.isLocked());
        fixture.active.clear();
        PlaylistActions locked = fixture.actions(new ReentrantLock() {
            @Override public boolean tryLock() { return false; }
        });
        assertThrows(StorageException.class, () -> locked.perform(PlaylistActions.Action.DELETE, LOCAL));
        assertTrue(fixture.deletedFiles.isEmpty());
        try (CatalogStore store = fixture.open()) { assertNotNull(store.playlist(URL)); }
    }

    @Test public void exportFailureRestoresTheDeletedSourceAndEverySongCheckpoint() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failNextExport = true;
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.DELETE, REMOTE));
        try (CatalogStore store = fixture.open()) {
            assertEquals(DOCUMENT, store.playlist(URL).documentUri());
            assertEquals("../Music/shared.m4a", store.songs(URL).get(0).localPath());
            assertEquals(2, store.playlists().size());
        }
        assertEquals(2, fixture.exports);
        assertFalse(fixture.lock.isLocked());
        assertTrue(fixture.deletedFiles.isEmpty());
    }

    @Test public void unavailableWorkStatusFailsClosedWithoutDeletingOrQueuing() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failStatus = true;
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.DELETE, LOCAL));
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.DELETE, REMOTE));
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.SYNC, REMOTE));
        assertTrue(fixture.deletedFiles.isEmpty());
        assertTrue(fixture.queued.isEmpty());
        assertFalse(fixture.lock.isLocked());
    }

    @Test public void localMergeKeepsDropDirectionAndNeverChangesCatalogOrQueuesSync() throws Exception {
        Fixture fixture = new Fixture();
        PlaylistActions.Target destination = new PlaylistActions.Target("content://library/Target.m3u", false);
        assertEquals(PlaylistActions.Outcome.MERGED, fixture.actions.merge(LOCAL, destination));
        assertEquals(List.of(DOCUMENT, destination.identity()), fixture.mergedFiles);
        assertTrue(fixture.deletedFiles.isEmpty());
        assertTrue(fixture.queued.isEmpty());
        assertEquals(0, fixture.exports);
        assertFalse(fixture.lock.isLocked());
    }

    @Test public void mergeRejectsRemoteSelfBusyAndUnavailableStatusWithoutMutating() throws Exception {
        Fixture fixture = new Fixture();
        PlaylistActions.Target destination = new PlaylistActions.Target("content://library/Target.m3u", false);
        assertThrows(StorageException.class, () -> fixture.actions.merge(REMOTE, destination));
        assertThrows(StorageException.class, () -> fixture.actions.merge(LOCAL, REMOTE));
        assertThrows(StorageException.class, () -> fixture.actions.merge(LOCAL, LOCAL));
        fixture.active.add(OTHER);
        assertThrows(StorageException.class, () -> fixture.actions.merge(LOCAL, destination));
        fixture.active.clear();
        fixture.failStatus = true;
        assertThrows(StorageException.class, () -> fixture.actions.merge(LOCAL, destination));
        fixture.failStatus = false;
        PlaylistActions locked = fixture.actions(new ReentrantLock() {
            @Override public boolean tryLock() { return false; }
        });
        assertThrows(StorageException.class, () -> locked.merge(LOCAL, destination));
        assertTrue(fixture.mergedFiles.isEmpty());
        assertFalse(fixture.lock.isLocked());
    }

    @Test public void localRenameReturnsTheNewIdentityWithoutTouchingCatalogOrDownloads() throws Exception {
        Fixture fixture = new Fixture();
        PlaylistDocument renamed = fixture.actions.rename(LOCAL, "  New name  ");
        assertEquals("New name", renamed.getName());
        assertEquals("renamed:" + DOCUMENT, renamed.getDocumentUri());
        assertEquals(List.of(DOCUMENT, "New name"), fixture.renamedFiles);
        assertTrue(fixture.deletedFiles.isEmpty());
        assertTrue(fixture.queued.isEmpty());
        assertEquals(0, fixture.exports);
        assertFalse(fixture.lock.isLocked());
        try (CatalogStore store = fixture.open()) {
            assertEquals(DOCUMENT, store.playlist(URL).documentUri());
            assertEquals("../Music/shared.m4a", store.songs(URL).get(0).localPath());
        }
    }

    @Test public void renameRejectsRemoteInvalidBusyAndUnavailableStatusBeforeStorage() throws Exception {
        Fixture fixture = new Fixture();
        assertThrows(StorageException.class, () -> fixture.actions.rename(REMOTE, "New"));
        assertThrows(StorageException.class, () -> fixture.actions.rename(LOCAL, " "));
        assertThrows(StorageException.class, () -> fixture.actions.rename(LOCAL, "../Outside"));
        fixture.active.add(OTHER);
        assertThrows(StorageException.class, () -> fixture.actions.rename(LOCAL, "New"));
        fixture.active.clear();
        fixture.failStatus = true;
        assertThrows(StorageException.class, () -> fixture.actions.rename(LOCAL, "New"));
        fixture.failStatus = false;
        var locked = fixture.actions(new ReentrantLock() {
            @Override public boolean tryLock() { return false; }
        });
        assertThrows(StorageException.class, () -> locked.rename(LOCAL, "New"));
        assertTrue(fixture.renamedFiles.isEmpty());
        assertFalse(fixture.lock.isLocked());
    }

    @Test public void rejectedRenamePropagatesWithoutDeletingFilesAndReleasesTheLock() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failRename = true;
        assertThrows(StorageException.class, () -> fixture.actions.rename(LOCAL, "Existing"));
        assertTrue(fixture.deletedFiles.isEmpty());
        assertTrue(fixture.renamedFiles.isEmpty());
        assertFalse(fixture.lock.isLocked());
    }

    private static final class Fixture implements PlaylistActions.Catalogs, PlaylistActions.Jobs {
        final Map<String, String> disk = new HashMap<>();
        final Set<String> active = new HashSet<>();
        final List<String> queued = new ArrayList<>();
        final List<String> deletedFiles = new ArrayList<>();
        final List<String> mergedFiles = new ArrayList<>();
        final List<String> renamedFiles = new ArrayList<>();
        final ReentrantLock lock = new ReentrantLock();
        final PlaylistActions actions = actions(lock);
        boolean failNextExport;
        boolean failStatus;
        boolean failRename;
        int exports;

        Fixture() throws IOException {
            try (CatalogStore store = open()) {
                for (String url : List.of(URL, OTHER)) {
                    store.putPlaylist(new CatalogPlaylist(url, "Playlist", url.equals(URL) ? DOCUMENT : "",
                            true, 1, 0));
                    store.putSong(CatalogSong.pending(url, url,
                            new RemoteTrack("same", "Title", "Artist", "", 1, 120, ""))
                            .completed("video", "../Music/shared.m4a"));
                }
            }
        }

        PlaylistActions actions(ReentrantLock configurationLock) {
            return new PlaylistActions(this, new PlaylistActions.LocalFiles() {
                @Override public void delete(String uri) { deletedFiles.add(uri); }
                @Override public PlaylistDocument rename(String uri, String name) throws StorageException {
                    if (failRename) throw new StorageException("Rename rejected");
                    renamedFiles.add(uri);
                    renamedFiles.add(name);
                    return new PlaylistDocument(name, "renamed:" + uri, List.of());
                }
                @Override public void merge(String source, String target) {
                    mergedFiles.add(source);
                    mergedFiles.add(target);
                }
            }, this, configurationLock);
        }

        @Override public CatalogStore open() throws IOException {
            return new CsvCatalogStore(new CsvCatalogStore.Files() {
                @Override public String read(String name) { return disk.getOrDefault(name, ""); }
                @Override public void write(String name, String text) { disk.put(name, text); }
            });
        }

        @Override public void export(CatalogStore store) throws IOException {
            exports++;
            if (failNextExport) {
                failNextExport = false;
                throw new IOException("Full disk");
            }
        }

        @Override public Set<String> activeSources() throws IOException {
            if (failStatus) throw new IOException("Work status unavailable");
            return Set.copyOf(active);
        }

        @Override public void sync(PlaylistLink playlist) {
            queued.add(playlist.url());
            active.add(playlist.url());
        }
    }
}
