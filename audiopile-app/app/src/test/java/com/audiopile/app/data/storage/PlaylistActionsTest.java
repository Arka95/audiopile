package com.audiopile.app.data.storage;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import com.audiopile.core.model.PlaylistDocument;
import com.audiopile.core.model.PlaylistEntry;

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

    @Test public void pastedStoreLinkSyncsTheMatchingSource() throws Exception {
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

    @Test public void aRunningSyncOfAllPlaylistsHoldsEveryStoredPlaylistButNotANewLink() throws Exception {
        Fixture fixture = new Fixture();
        fixture.active.add(PlaylistActions.IJobs.ALL_SOURCES);
        String newUrl = "https://open.spotify.com/playlist/New";
        assertEquals(PlaylistActions.Outcome.SYNC_ALREADY_ACTIVE,
                fixture.actions.perform(PlaylistActions.Action.SYNC, REMOTE));
        assertEquals(PlaylistActions.Outcome.DOWNLOAD_QUEUED,
                fixture.actions.addOrSync(List.of(new PlaylistLink(URL), new PlaylistLink(newUrl))));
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

    @Test public void localDeletionKeepsTheRemoteStoreAndTrackCheckpoints() throws Exception {
        Fixture fixture = new Fixture();
        assertEquals(PlaylistActions.Outcome.DELETED,
                fixture.actions.perform(PlaylistActions.Action.DELETE, LOCAL));
        assertEquals(List.of(DOCUMENT), fixture.deletedFiles);
        try (IPlaylistStore store = fixture.open()) {
            assertNotNull(store.playlist(URL));
            assertEquals("../Music/shared.m4a", store.tracks(URL).get(0).localPath());
        }
    }

    @Test public void remoteDeletionKeepsLocalDocumentsAndOtherPlaylistOccurrences() throws Exception {
        Fixture fixture = new Fixture();
        fixture.actions.perform(PlaylistActions.Action.DELETE, REMOTE);
        try (IPlaylistStore store = fixture.open()) {
            assertNull(store.playlist(URL));
            assertTrue(store.tracks(URL).isEmpty());
            assertNotNull(store.playlist(OTHER));
            assertEquals("../Music/shared.m4a", store.tracks(OTHER).get(0).localPath());
        }
        assertTrue(fixture.deletedFiles.isEmpty());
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
        try (IPlaylistStore store = fixture.open()) { assertNotNull(store.playlist(URL)); }
    }

    @Test public void failedStoreWriteIsReportedAndReleasesTheLibraryLock() throws Exception {
        Fixture fixture = new Fixture();
        fixture.failNextWrite = true;
        assertThrows(StorageException.class, () -> fixture.actions.perform(PlaylistActions.Action.DELETE, REMOTE));
        assertFalse(fixture.lock.isLocked());
        assertTrue(fixture.deletedFiles.isEmpty());
        try (IPlaylistStore store = fixture.open()) {
            assertNotNull(store.playlist(OTHER));
        }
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

    @Test public void localMergeKeepsDropDirectionAndMovesItsRemotePlaylistsToTheTarget() throws Exception {
        Fixture fixture = new Fixture();
        PlaylistActions.Target destination = new PlaylistActions.Target("content://library/Target.m3u", false);
        assertEquals(PlaylistActions.Outcome.MERGED, fixture.actions.merge(LOCAL, destination));
        assertEquals(List.of("save:" + destination.identity(), "delete:" + DOCUMENT), fixture.mergedFiles);
        assertTrue(fixture.deletedFiles.isEmpty());
        assertTrue(fixture.queued.isEmpty());
        assertFalse(fixture.lock.isLocked());
        assertLocal(fixture, URL, "Target");
        assertLocal(fixture, OTHER, "Playlist");
    }

    @Test public void aFailedMergeShowsItsOwnMessageAndReleasesTheLibraryLock() throws Exception {
        Fixture fixture = new Fixture();
        PlaylistActions.Target destination = new PlaylistActions.Target("content://library/Target.m3u", false);
        fixture.failMergedDeletion = true;
        StorageException failure = assertThrows(StorageException.class,
                () -> fixture.actions.merge(LOCAL, destination));
        assertTrue(failure.getMessage().contains("Songs were merged"));
        assertFalse(fixture.lock.isLocked());
    }

    /** Checks which local playlist a remote one belongs to after the Store is read again. */
    private static void assertLocal(Fixture fixture, String url, String name) throws IOException {
        try (IPlaylistStore store = fixture.open()) {
            assertEquals(name, store.playlist(url).localPlaylist());
        }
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

    @Test public void localRenameReturnsTheNewIdentityAndItsRemotePlaylistsFollow() throws Exception {
        Fixture fixture = new Fixture();
        PlaylistDocument renamed = fixture.actions.rename(LOCAL, "  New name  ");
        assertEquals("New name", renamed.getName());
        assertEquals("renamed:" + DOCUMENT, renamed.getDocumentUri());
        assertEquals(List.of(DOCUMENT, "New name"), fixture.renamedFiles);
        assertTrue(fixture.deletedFiles.isEmpty());
        assertTrue(fixture.queued.isEmpty());
        assertFalse(fixture.lock.isLocked());
        try (IPlaylistStore store = fixture.open()) {
            assertEquals("../Music/shared.m4a", store.tracks(URL).get(0).localPath());
        }
        assertLocal(fixture, URL, "New name");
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

    private static final class Fixture implements PlaylistActions.IStores, PlaylistActions.IJobs {
        final Map<String, String> disk = new HashMap<>();
        final Set<String> active = new HashSet<>();
        final List<String> queued = new ArrayList<>();
        final List<String> deletedFiles = new ArrayList<>();
        final List<String> mergedFiles = new ArrayList<>();
        final List<String> renamedFiles = new ArrayList<>();
        final ReentrantLock lock = new ReentrantLock();
        final PlaylistActions actions = actions(lock);
        boolean failNextWrite;
        boolean failStatus;
        boolean failRename;
        boolean failMergedDeletion;

        Fixture() throws IOException {
            try (IPlaylistStore store = open()) {
                for (String url : List.of(URL, OTHER)) {
                    store.putPlaylist(new StoredPlaylist(url, "Playlist", true, 1, 0)
                            .withLocalPlaylist(url.equals(URL) ? "One" : "Playlist"));
                    store.putTrack(StoredTrack.pending(url, url,
                            new ProviderTrack("same", "Title", "Artist", "", 1, 120, ""))
                            .completed("video", "../Music/shared.m4a"));
                }
            }
        }

        PlaylistActions actions(ReentrantLock configurationLock) {
            return new PlaylistActions(this, new PlaylistActions.ILocalFiles() {
                @Override public void delete(String uri) { deletedFiles.add(uri); }
                @Override public PlaylistDocument load(String uri) {
                    return new PlaylistDocument(uri.substring(uri.lastIndexOf('/') + 1).replace(".m3u", ""), uri,
                            List.of());
                }
                @Override public PlaylistDocument rename(String uri, String name) throws StorageException {
                    if (failRename) throw new StorageException("Rename rejected");
                    renamedFiles.add(uri);
                    renamedFiles.add(name);
                    return new PlaylistDocument(name, "renamed:" + uri, List.of());
                }
                @Override public void save(PlaylistDocument playlist, List<PlaylistEntry> entries) {
                    mergedFiles.add("save:" + playlist.getDocumentUri());
                }
                @Override public void delete(PlaylistDocument playlist) throws StorageException {
                    if (failMergedDeletion) throw new StorageException("Delete rejected");
                    mergedFiles.add("delete:" + playlist.getDocumentUri());
                }
            }, this, configurationLock);
        }

        @Override public IPlaylistStore open() throws IOException {
            return new CsvPlaylistStore(new ITextFiles() {
                @Override public String read(String name) { return disk.getOrDefault(name, ""); }
                @Override public void write(String name, String text) throws IOException {
                    if (failNextWrite) {
                        failNextWrite = false;
                        throw new IOException("Full disk");
                    }
                    disk.put(name, text);
                }
            });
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
