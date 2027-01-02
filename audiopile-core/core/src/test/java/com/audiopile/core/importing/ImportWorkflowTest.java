package com.audiopile.core.importing;

import com.audiopile.core.importing.providers.amazon.AmazonLinks;
import com.audiopile.core.importing.providers.spotify.SpotifyPlaylistImporter;
import com.audiopile.core.importing.providers.spotify.SpotifyPlaylistImporterTest;
import com.audiopile.core.importing.providers.youtube.YouTubePlaylistImporter;
import com.audiopile.core.downloader.NewPipePlaylistMetadataTest;
import com.audiopile.core.importing.providers.youtube.YouTubePlaylistImporterTest;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import java.io.File;
import java.io.IOException;
import java.util.*;
import org.junit.Test;

import static org.junit.Assert.*;
/** Offline pipeline behavior with in-memory persistence and fake source/download/storage effects. */
public class ImportWorkflowTest {
    private static final String URL = "https://music.amazon.in/playlists/ONE";
    private static final ProviderTrack FIRST = track("A", 1);
    private static final ProviderTrack SECOND = track("B", 2);

    @Test public void borrowedDownloaderRemainsUsableAcrossGroupsAndRuns() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            class Stateful implements IAudioDownloader {
                boolean closed;
                int searches;
                public String search(ProviderTrack track, int variant, Set<String> excluded) {
                    if (closed) throw new IllegalStateException("closed");
                    searches++;
                    return "video";
                }
                public File download(ProviderTrack track, String url, boolean fresh) {
                    if (closed) throw new IllegalStateException("closed");
                    return new File(track.trackId() + ".mp3");
                }
                public boolean quarantineInvalidSource() { return false; }
                public void close() { closed = true; }
            }
            Stateful downloader = new Stateful();
            IPlaylistImporter importer = (playlist, stop) ->
                    new ProviderPlaylist(playlist, "Playlist", List.of(FIRST, SECOND), true, 2);
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new DownloadRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("borrowed"));
            assertEquals(2, workflow.run(URL, false).downloaded());
            assertEquals(2, workflow.run(URL, false).reused());
            assertEquals(2, downloader.searches);
            assertFalse(downloader.closed);
            downloader.close();
            assertTrue(downloader.closed);
        }
    }

    @Test public void retriesAgeBlockedAudioAndPublishesPartialSuccess() throws Exception {
        MemoryFiles files = new MemoryFiles();
        try (IPlaylistStore store = new CsvPlaylistStore(files)) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.ageBlock = true;
            ImportWorkflow workflow = workflow(store, library, downloader, List.of(FIRST, SECOND), () -> {});
            ImportWorkflow.Report result = workflow.run(URL, false);
            assertEquals(2, result.downloaded());
            assertEquals(3, downloader.downloads);
            assertEquals(1, downloader.audioFallbacks);
            assertEquals(1, library.publications);
            assertEquals(1, library.exports);
            assertTrue(store.tracks(URL).stream().allMatch(StoredTrack::published));
            assertTrue(store.playlist(URL).lastSyncedAt() > 0);
            assertEquals(store.playlist(URL).lastSyncedAt(), library.lastExportedSync);
        }
        try (IPlaylistStore reloaded = new CsvPlaylistStore(files)) {
            assertEquals(2, reloaded.tracks(URL).size());
            assertTrue(reloaded.tracks(URL).stream().allMatch(track -> StoredTrack.DOWNLOADED.equals(track.status())));
            assertTrue(reloaded.playlist(URL).lastSyncedAt() > 0);
        }
    }

    @Test public void failuresDoNotPreventSuccessfulTracksFromBeingPublished() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            store.putPlaylist(new StoredPlaylist(URL, "Playlist", true, 2, 0).withLastSyncedAt(123));
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.failSecond = true;
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(1, report.downloaded());
            assertEquals(1, report.failed());
            assertEquals(1, library.published.size());
            assertEquals("invalid_input", store.tracks(URL).get(1).errorCode());
            assertEquals(123, store.playlist(URL).lastSyncedAt());
        }
    }

    @Test public void cancellationFinalizesAlreadyCommittedTracks() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.cancelSecond = true;
            assertThrows(InterruptedException.class, () -> workflow(store, library, downloader,
                    List.of(FIRST, SECOND), () -> {}).run(URL, false));
            assertEquals(1, library.publications);
            assertEquals(1, library.exports);
            assertTrue(store.tracks(URL).get(0).published());
            assertFalse(store.tracks(URL).get(1).published());
            assertEquals(0, store.playlist(URL).lastSyncedAt());
        }
    }

    /** Scripted downloader: the first {@code denied} downloads fail with HTTP 403, later ones succeed. */
    private static final class DeniedThenGood implements IAudioDownloader {
        final int denied;
        final List<String> downloaded = new ArrayList<>();
        final List<Set<String>> exclusions = new ArrayList<>();
        DeniedThenGood(int denied) { this.denied = denied; }
        @Override public String search(ProviderTrack track, int variant, Set<String> excluded) {
            exclusions.add(Set.copyOf(excluded));
            return "link-" + variant;
        }
        @Override public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
            downloaded.add(url);
            if (downloaded.size() <= denied) throw new ImportFailure(ImportFailure.Code.ACCESS_DENIED, 403, "Denied");
            return new File(track.trackId() + ".mp3");
        }
        @Override public boolean quarantineInvalidSource() { return false; }
    }

    private static ImportWorkflow.Report runDenied(IPlaylistStore store, DeniedThenGood downloader) throws Exception {
        return new ImportWorkflow(store,
                (playlist, stop) -> new ProviderPlaylist(playlist, "Playlist", List.of(FIRST), true, 1),
                downloader, new FakeLibrary(), new DownloadRetryHandler(delay -> {}), () -> {},
                progress -> {}, new ImportMetrics("denied")).run(URL, false);
    }

    @Test public void firstAccessDeniedRetriesTheSameVideoWithoutSearchingAgain() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            DeniedThenGood downloader = new DeniedThenGood(1);
            ImportWorkflow.Report report = runDenied(store, downloader);
            assertEquals(1, report.downloaded());
            assertEquals(0, report.failed());
            assertEquals(List.of("link-0", "link-0"), downloader.downloaded);
            assertEquals(List.of(Set.<String>of()), downloader.exclusions);
            assertEquals(2, store.tracks(URL).get(0).attempts());
            assertEquals("link-0", store.tracks(URL).get(0).youtubeUrl());
        }
    }

    @Test public void secondAccessDeniedForTheSameVideoExcludesItAndPicksAnotherVideo() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            DeniedThenGood downloader = new DeniedThenGood(2);
            ImportWorkflow.Report report = runDenied(store, downloader);
            assertEquals(1, report.downloaded());
            assertEquals(List.of("link-0", "link-0", "link-1"), downloader.downloaded);
            assertEquals(List.of(Set.<String>of(), Set.of("link-0")), downloader.exclusions);
            assertEquals("link-1", store.tracks(URL).get(0).youtubeUrl());
        }
    }

    @Test public void repeatedAccessDeniedStopsAtThreeAttemptsWithTheAccessDeniedCode() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            DeniedThenGood downloader = new DeniedThenGood(Integer.MAX_VALUE);
            ImportWorkflow.Report report = runDenied(store, downloader);
            assertEquals(0, report.downloaded());
            assertEquals(1, report.failed());
            assertEquals(List.of("link-0", "link-0", "link-1"), downloader.downloaded);
            StoredTrack stored = store.tracks(URL).get(0);
            assertEquals(StoredTrack.FAILED, stored.status());
            assertEquals("access_denied", stored.errorCode());
            assertEquals(3, stored.attempts());
            assertEquals(403, stored.returnCode());
        }
    }

    @Test public void spotifyImporterUsesTheSameTypedActionChain() throws Exception {
        String sourceUrl = SpotifyPlaylistImporterTest.URL;
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            ProviderPlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) ->
                    SpotifyPlaylistImporterTest.page(1,
                            SpotifyPlaylistImporterTest.item(SpotifyPlaylistImporterTest.FIRST)));
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportMetrics metrics = new ImportMetrics("typed-run");
            ImportWorkflow workflow = new ImportWorkflow(store, new PlaylistImporterRegistry(List.of(importer)),
                    downloader, library, new DownloadRetryHandler(delay -> {}), () -> {}, progress -> {}, metrics);
            ImportWorkflow.Report result = workflow.run(new ImportStages.Request(
                    new PlaylistLink(sourceUrl + "?si=share"), false));
            assertEquals(1, result.downloaded());
            assertEquals(1, result.publication().newlyPublished());
            assertEquals(sourceUrl, result.publication().playlist().orElseThrow().url());
            assertEquals(1, library.exports);
            assertTrue(store.tracks(sourceUrl).get(0).published());
            assertTrue(metrics.spans().keySet().containsAll(
                    List.of("import_playlist", "download_audio", "publish_playlists")));
        }
    }

    @Test public void exposedSpotifyTracksArePublishedWithoutLosingTheSourceTotal() throws Exception {
        String sourceUrl = SpotifyPlaylistImporterTest.URL;
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            ProviderPlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) -> {
                if (url.contains("/embed/")) throw new IOException("Unavailable");
                return SpotifyPlaylistImporterTest.page(5,
                        SpotifyPlaylistImporterTest.item(SpotifyPlaylistImporterTest.FIRST));
            });
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new DownloadRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("limited"));
            ImportWorkflow.Report result = workflow.run(sourceUrl, false);
            assertEquals(1, result.total());
            assertEquals(1, result.downloaded());
            assertEquals(5, result.expectedCount());
            assertFalse(result.countVerified());
            assertEquals(1, library.publications);
            assertEquals(5, store.playlist(sourceUrl).expectedCount());
            assertTrue(store.tracks(sourceUrl).get(0).published());
        }
    }

    @Test public void youtubeImporterRefreshReusesAudioThroughTheSameTypedActionChain() throws Exception {
        String sourceUrl = YouTubePlaylistImporterTest.URL;
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            ProviderPlaylistImporter importer = new YouTubePlaylistImporter((playlist, stop) ->
                    NewPipePlaylistMetadataTest.page(playlist, 5,
                            NewPipePlaylistMetadataTest.video(YouTubePlaylistImporterTest.FIRST)));
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, new PlaylistImporterRegistry(List.of(importer)),
                    downloader, library, new DownloadRetryHandler(delay -> {}), () -> {}, progress -> {},
                    new ImportMetrics("youtube-run"));
            ImportWorkflow.Report result = workflow.run(YouTubePlaylistImporterTest.MUSIC_URL, false);
            assertEquals(1, result.downloaded());
            assertEquals(5, result.expectedCount());
            assertFalse(result.countVerified());
            assertEquals(Provider.YOUTUBE, store.playlist(sourceUrl).type());
            assertTrue(store.tracks(sourceUrl).get(0).published());
            assertEquals(1, library.publications);
            assertEquals(1, workflow.run(sourceUrl, false).reused());
            assertEquals(1, downloader.downloads);
            assertEquals(1, store.tracks(sourceUrl).size());
        }
    }

    @Test public void invalidImporterOutputCannotReachDownloads() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            ProviderPlaylistImporter importer = new ProviderPlaylistImporter(Provider.AMAZON) {
                protected String canonicalUrl(String url) { return AmazonLinks.canonical(url); }
                protected ProviderPlaylist extract(PlaylistLink playlist, ICancellation stop) {
                    return new ProviderPlaylist("https://music.amazon.in/playlists/WRONG",
                            "Wrong", List.of(FIRST), true, 1);
                }
            };
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new DownloadRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("invalid"));
            ImportFailure failure = assertThrows(ImportFailure.class, () -> workflow.run(URL, false));
            assertEquals(ImportFailure.Code.INVALID_INPUT, failure.code());
            assertEquals(0, downloader.downloads);
            assertEquals(1, library.exports);
            assertTrue(store.playlists().isEmpty());
        }
    }

    @Test public void formatFailureDoesNotRetryOrAppendTracksToAnExistingPlaylist() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            StoredPlaylist existing = new StoredPlaylist(URL, "Existing", true, 1, 0);
            StoredTrack track = StoredTrack.pending("existing", URL, FIRST);
            store.putPlaylist(existing);
            store.putTrack(track);
            java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
            IPlaylistImporter importer = (playlist, stop) -> {
                reads.incrementAndGet();
                throw ImportFailure.sourceFormatChanged("The source data could not be parsed.");
            };
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new DownloadRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("format"));
            ImportFailure failure = assertThrows(ImportFailure.class, () -> workflow.run(URL, false));
            assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, failure.code());
            assertEquals(1, reads.get());
            assertEquals(0, downloader.downloads);
            assertEquals(existing, store.playlist(URL));
            assertEquals(List.of(track), store.tracks(URL));
            assertEquals(1, library.exports);
        }
    }

    @Test public void cancellationRetainsItsCauseWhenMandatoryPublicationAlsoFails() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            library.failPublication = true;
            FakeDownloader downloader = new FakeDownloader();
            downloader.cancelSecond = true;
            InterruptedException failure = assertThrows(InterruptedException.class,
                    () -> workflow(store, library, downloader, List.of(FIRST, SECOND), () -> {}).run(URL, false));
            assertEquals(1, failure.getSuppressed().length);
            assertTrue(failure.getSuppressed()[0] instanceof IOException);
            assertEquals(1, library.exports);
            assertFalse(store.tracks(URL).get(0).published());
            assertEquals(0, store.playlist(URL).lastSyncedAt());
        }
    }

    @Test public void publicationFailureRecoversWithoutRedownloading() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            library.failPublication = true;
            assertThrows(IOException.class, () -> workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false));
            assertFalse(store.tracks(URL).get(0).published());
            library.failPublication = false;
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, true);
            assertEquals(1, downloader.downloads);
            assertTrue(store.tracks(URL).get(0).published());
            assertTrue(store.playlist(URL).lastSyncedAt() > 0);
        }
    }

    @Test public void exportFailureIsSuppressedWhenPublicationAlreadyFailed() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            library.failPublication = true;
            library.failExport = true;
            IOException failure = assertThrows(IOException.class, () -> workflow(store, library,
                    new FakeDownloader(), List.of(FIRST), () -> {}).run(URL, false));
            assertEquals("Provider unavailable", failure.getMessage());
            assertEquals(1, failure.getSuppressed().length);
            assertEquals("Export unavailable", failure.getSuppressed()[0].getMessage());
            assertEquals(1, library.exports);
        }
    }

    @Test public void retryRecoversAnExistingFileWithoutPublishingAnotherPlaylist() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            library.exists = true;
            workflow(store, library, new FakeDownloader(), List.of(FIRST), () -> {}).run(URL, false);
            assertEquals(0, library.publications);
            assertTrue(store.tracks(URL).get(0).published());
        }
    }

    @Test public void laterSyncsAddEachNewSongToTheLocalPlaylistOnce() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            List<ProviderTrack> grown = List.of(FIRST, track("New", 2));

            workflow(store, library, downloader, grown, () -> {}).run(URL, false);
            workflow(store, library, downloader, grown, () -> {}).run(URL, false);

            assertEquals(List.of("New"), library.appended);
            assertEquals(1, library.publications);
        }
    }

    @Test public void syncRecreatesADeletedLocalPlaylistWithTheSongsOfEveryRemotePlaylistMergedIntoIt()
            throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            String merged = "https://music.amazon.in/playlists/MERGED";
            store.putPlaylist(new StoredPlaylist(merged, "Merged", true, 2, 0)
                    .withLocalPlaylist("Playlist"));
            store.putTracks(List.of(
                    StoredTrack.pending("same", merged, FIRST).completed("url", "../Music/A.mp3").markPublished(),
                    StoredTrack.pending("other", merged, SECOND).completed("url", "../Music/B.mp3").markPublished()));
            library.exists = false;

            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);

            assertEquals(2, library.publications);
            assertEquals(List.of("../Music/A.mp3", "../Music/B.mp3"),
                    library.published.stream().map(StoredTrack::localPath).toList());
            assertEquals(1, downloader.downloads);
            assertTrue(store.playlist(URL).lastSyncedAt() > 0);
        }
    }

    @Test public void anotherFileOfASongInTheLocalPlaylistIsNotAddedButADifferentSongWithItsTitleIs() {
        List<PlaylistEntry> existing = List.of(
                new PlaylistEntry("../Music/old.mp3", "STAY", "Artist, Justin Bieber", 142),
                new PlaylistEntry("../Music/original.m4a", "In The End", "LINKIN PARK", 216),
                new PlaylistEntry("../Music/venom.m4a", "Venom (Music From The Motion Picture)", "Eminem", 270));
        List<PlaylistEntry> result = PlaylistPublication.appendNew(existing, List.of(
                timed("STAY [Explicit]", 141, "../Music/new.m4a"), timed("Venom", 235, "../Music/other.m4a"),
                timed("In The End (Remix)", 217, "../Music/remix.m4a")));
        assertEquals(List.of("../Music/old.mp3", "../Music/original.m4a", "../Music/venom.m4a",
                        "../Music/other.m4a", "../Music/remix.m4a"),
                result.stream().map(PlaylistEntry::getPath).toList());
    }

    @Test public void unavailablePlaylistLookupDoesNotCreateAnotherFile() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            library.failLookup = true;
            assertThrows(IOException.class, () -> workflow(store, library, new FakeDownloader(),
                    List.of(FIRST), () -> {}).run(URL, false));
            assertEquals(0, library.publications);
            assertFalse(store.tracks(URL).get(0).published());
        }
    }

    @Test public void failedExportRetainsLastSuccessfulSyncAndRetryAdvancesItWithoutRedownloading() throws Exception {
        MemoryFiles files = new MemoryFiles();
        try (IPlaylistStore store = new CsvPlaylistStore(files)) {
            store.putPlaylist(new StoredPlaylist(URL, "Playlist", true, 1, 0).withLastSyncedAt(123));
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            library.failExport = true;
            assertThrows(IOException.class, () -> workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false));
            assertEquals(123, store.playlist(URL).lastSyncedAt());
            library.failExport = false;
            ImportWorkflow.Report result = workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false);
            assertEquals(1, result.reused());
            assertEquals(1, downloader.downloads);
            assertTrue(store.playlist(URL).lastSyncedAt() > 123);
            assertEquals(store.playlist(URL).lastSyncedAt(), library.lastExportedSync);
            assertEquals(library.lastExportedSync, result.publication().playlist().orElseThrow().lastSyncedAt());
        }
        try (IPlaylistStore reopened = new CsvPlaylistStore(files)) {
            assertTrue(reopened.playlist(URL).lastSyncedAt() > 123);
        }
    }

    @Test public void repeatedOccurrencesDownloadOnceAndKeepBothMemberships() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(FIRST, FIRST), () -> {}).run(URL, false);
            assertEquals(1, report.downloaded());
            assertEquals(1, report.reused());
            assertEquals(1, downloader.downloads);
            assertEquals(2, library.published.size());
            workflow(store, library, downloader, List.of(FIRST, FIRST), () -> {}).run(URL, false);
            assertEquals(2, store.tracks(URL).size());
            assertEquals(1, downloader.downloads);
        }
    }

    @Test public void refreshingAPlaylistDownloadsOnlyNewTracks() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            assertEquals(1, downloader.downloads);

            ImportWorkflow.Report refreshed = workflow(store, library, downloader,
                    List.of(FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(1, refreshed.downloaded());
            assertEquals(1, refreshed.reused());
            assertEquals(2, downloader.downloads);
            assertEquals(2, store.tracks(URL).size());
            assertEquals(1, library.published.size());
            assertEquals(1, library.publications);
            assertEquals(1, refreshed.publication().newlyPublished());

            workflow(store, library, downloader, List.of(FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(2, downloader.downloads);
            assertEquals(2, store.tracks(URL).size());
        }
    }

    @Test public void deletedBlacklistedTracksStayExcludedAcrossSourceRefreshAndOtherPlaylists() throws Exception {
        MemoryFiles files = new MemoryFiles();
        FakeLibrary library = new FakeLibrary();
        FakeDownloader downloader = new FakeDownloader();
        try (IPlaylistStore store = new CsvPlaylistStore(files)) {
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            store.deleteTrack(store.tracks(URL).get(0).key());
        }
        library.blacklist.add(FIRST.identity());
        try (IPlaylistStore store = new CsvPlaylistStore(files)) {
            ImportWorkflow.Report result = workflow(store, library, downloader,
                    List.of(FIRST, FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(1, result.total());
            assertEquals(1, result.downloaded());
            assertEquals(2, downloader.downloads);
            assertEquals(List.of(SECOND.identity()),
                    store.tracks(URL).stream().map(track -> track.track().identity()).toList());
            assertEquals(1, library.publications);
            String other = "https://music.amazon.in/playlists/OTHER";
            ImportWorkflow otherPlaylist = new ImportWorkflow(store,
                    (playlist, stop) -> new ProviderPlaylist(playlist, "Other playlist", List.of(FIRST), true, 1),
                    downloader, library, new DownloadRetryHandler(delay -> {}), () -> {},
                    progress -> {}, new ImportMetrics("other"));
            assertEquals(0, otherPlaylist.run(other, false).total());
            assertTrue(store.tracks(other).isEmpty());
            assertEquals(2, downloader.downloads);
        }
    }

    @Test public void retryPrunesExistingExcludedCheckpointsBeforeOpeningADownloader() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            store.putPlaylist(new StoredPlaylist(URL, "Playlist", true, 1, 0));
            store.putTrack(StoredTrack.pending("blocked", URL, FIRST));
            FakeLibrary library = new FakeLibrary();
            library.blacklist.add(FIRST.identity());
            ImportWorkflow workflow = new ImportWorkflow(store,
                    (playlist, stop) -> { throw new AssertionError("Retry should use the saved store"); },
                    (track, percent) -> { throw new AssertionError("Excluded tracks must not open a downloader"); },
                    1, library, new DownloadRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("retry"));
            assertEquals(0, workflow.run(URL, true).total());
            assertTrue(store.tracks(URL).isEmpty());
        }
    }

    @Test(timeout = 5000) public void parallelIdentitiesReuseDuplicatesAndPersistEverySuccessfulOccurrence() throws Exception {
        MemoryFiles files = new MemoryFiles();
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.atomic.AtomicInteger downloads = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger closes = new java.util.concurrent.atomic.AtomicInteger();
        try (IPlaylistStore store = new CsvPlaylistStore(files)) {
            FakeLibrary library = new FakeLibrary();
            IAudioDownloaderFactory factory = (track, percent) -> new IAudioDownloader() {
                public String search(ProviderTrack item, int variant, Set<String> excluded) { return "video"; }
                public File download(ProviderTrack item, String url, boolean fresh) throws Exception {
                    downloads.incrementAndGet();
                    started.countDown();
                    assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
                    percent.accept(100);
                    return new File(item.trackId() + ".mp3");
                }
                public boolean quarantineInvalidSource() { return false; }
                public void close() { closes.incrementAndGet(); }
            };
            ImportWorkflow workflow = new ImportWorkflow(store,
                    (playlist, stop) -> new ProviderPlaylist(playlist, "Playlist", List.of(FIRST, FIRST, SECOND), true, 3),
                    factory, 3, library, new DownloadRetryHandler(delay -> {}), () -> {},
                    progress -> {}, new ImportMetrics("parallel-run"));
            ImportWorkflow.Report result = workflow.run(URL, false);
            assertEquals(2, result.downloaded());
            assertEquals(1, result.reused());
            assertEquals(0, result.failed());
            assertEquals(2, downloads.get());
            assertEquals(2, closes.get());
            assertEquals(3, library.published.size());
        }
        try (IPlaylistStore reloaded = new CsvPlaylistStore(files)) {
            assertEquals(3, reloaded.tracks(URL).size());
            assertTrue(reloaded.tracks(URL).stream().allMatch(StoredTrack::published));
        }
    }

    @Test public void resumeDoesNotResetAttemptBudget() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            store.putPlaylist(new StoredPlaylist(URL, "Playlist", true, 1, 0));
            StoredTrack track = StoredTrack.pending("key", URL, FIRST);
            for (int attempt = 0; attempt < 3; attempt++) track = track.beginAttempt("run");
            store.putTrack(track);
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow.Report report = workflow(store, new FakeLibrary(), downloader,
                    List.of(FIRST), () -> {}).run(URL, true);
            assertEquals(0, downloader.downloads);
            assertEquals(1, report.failed());
            assertEquals(3, store.tracks(URL).get(0).attempts());
        }
    }

    @Test public void publicationPreservesEditsAndCountsDuplicatePendingOccurrences() {
        StoredTrack first = StoredTrack.pending("1", URL, FIRST).completed("url", "../Music/A.mp3").markPublished();
        StoredTrack repeated = StoredTrack.pending("2", URL, FIRST).completed("url", "../Music/A.mp3");
        PlaylistEntry custom = new PlaylistEntry("../Music/custom.mp3", "Local edit", "Owner", 90);
        List<PlaylistEntry> result = PlaylistPublication.appendMissing(List.of(custom), List.of(first, repeated));
        assertSame(custom, result.get(0));
        assertEquals(2, result.size());
        assertEquals("../Music/A.mp3", result.get(1).getPath());
        assertEquals(2, PlaylistPublication.appendMissing(result, List.of(first, repeated)).size());
    }

    private static ImportWorkflow workflow(IPlaylistStore store, FakeLibrary library,
            FakeDownloader downloader, List<ProviderTrack> tracks, ICancellation cancellation) {
        return new ImportWorkflow(store, (playlist, stop) -> new ProviderPlaylist(playlist, "Playlist", tracks, true, tracks.size()),
                downloader, library, new DownloadRetryHandler(delay -> {}), cancellation,
                progress -> {}, new ImportMetrics("run"));
    }

    @Test public void coverArtDisabledReusesTracksWithoutCoverChecksOrRewrites() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ProviderTrack track = FIRST.withCoverArt("https://images.example/track.jpg", "");
            workflow(store, library, downloader, List.of(track), () -> {}).run(URL, false);
            StoredTrack previous = store.tracks(URL).get(0);
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(track), () -> {}).run(URL, false);
            assertEquals(1, report.reused());
            assertEquals(0, report.downloaded());
            assertEquals(1, downloader.downloads);
            assertEquals(0, library.coverArtChecks);
            assertEquals(previous, store.tracks(URL).get(0));
        }
    }

    @Test public void syncRefreshesCoverArtOnCompletedOccurrencesWithoutRedownloadingOrResettingThem() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.coverArtEnabled = true;
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            StoredTrack previous = store.tracks(URL).get(0);
            ProviderTrack refreshed = FIRST.withCoverArt("https://images.example/track.jpg",
                    "https://images.example/playlist.jpg");
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(refreshed), () -> {}).run(URL, false);
            StoredTrack updated = store.tracks(URL).get(0);
            assertEquals(1, report.reused());
            assertEquals(1, downloader.downloads);
            assertEquals(previous.withProviderDetails(refreshed), updated);
            assertEquals(List.of(refreshed), library.enrichments);
            assertEquals(List.of(previous.localPath()), library.enrichedPaths);
        }
    }

    @Test public void optionalCoverArtFailureKeepsDownloadedAudioAndCancellationStillFinalizes() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.coverArtEnabled = true;
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            library.coverArtFailure = new IOException("Unavailable image");
            assertEquals(1, workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false).reused());
            assertEquals(StoredTrack.DOWNLOADED, store.tracks(URL).get(0).status());
            library.coverArtFailure = new InterruptedException();
            assertThrows(InterruptedException.class, () -> workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false));
            assertEquals(1, downloader.downloads);
            assertEquals(3, library.exports);
            assertEquals(1, library.publications);
        }
    }

    @Test public void factoryFailurePreservesCloseAndCancellationErrors() throws Exception {
        try (IPlaylistStore store = new CsvPlaylistStore(new MemoryFiles())) {
            IOException closeFailure = new IOException("close");
            IllegalStateException cancelFailure = new IllegalStateException("cancel");
            IAudioDownloaderFactory factory = new IAudioDownloaderFactory() {
                public IAudioDownloader open(ProviderTrack track, java.util.function.IntConsumer progress) {
                    return new IAudioDownloader() {
                        public String search(ProviderTrack item, int variant, Set<String> excluded)
                                throws InterruptedException { throw new InterruptedException(); }
                        public File download(ProviderTrack item, String url, boolean fresh) { return null; }
                        public boolean quarantineInvalidSource() { return false; }
                        public void close() throws IOException { throw closeFailure; }
                    };
                }
                public void cancel() { throw cancelFailure; }
            };
            ImportWorkflow workflow = new ImportWorkflow(store,
                    (playlist, stop) -> new ProviderPlaylist(playlist, "Playlist", List.of(FIRST), true, 1),
                    factory, 1, new FakeLibrary(), new DownloadRetryHandler(delay -> {}), () -> {},
                    progress -> {}, new ImportMetrics("failure"));
            InterruptedException failure = assertThrows(InterruptedException.class, () -> workflow.run(URL, false));
            assertArrayEquals(new Throwable[]{closeFailure, cancelFailure}, failure.getSuppressed());
        }
    }

    /** A downloaded song with this title, length in seconds and audio path. */
    private static StoredTrack timed(String title, long seconds, String path) {
        return StoredTrack.pending(path, URL, new ProviderTrack(path, title, "Artist", "", 1, seconds, ""))
                .completed("url", path);
    }

    private static ProviderTrack track(String id, int position) {
        return new ProviderTrack(id, "Song " + id, "Artist", "Album", position, 120, "");
    }

    private static final class MemoryFiles implements ITextFiles {
        private final Map<String, String> content = new HashMap<>();
        public String read(String name) { return content.getOrDefault(name, ""); }
        public void write(String name, String text) { content.put(name, text); }
    }

    private static final class FakeDownloader implements IAudioDownloader {
        int downloads;
        int audioFallbacks;
        boolean ageBlock;
        boolean failSecond;
        boolean cancelSecond;
        boolean coverArtEnabled;
        public boolean coverArtEnabled() { return coverArtEnabled; }
        public String search(ProviderTrack track, int variant, Set<String> excluded) {
            if (variant > 0) { audioFallbacks++; assertFalse(excluded.isEmpty()); }
            return variant > 0 ? "audio" : "video";
        }
        public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
            downloads++;
            if (ageBlock && downloads == 1) throw new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, 401, "Age blocked");
            if (track.trackId().equals("B") && failSecond) throw new IllegalArgumentException("Invalid input");
            if (track.trackId().equals("B") && cancelSecond) throw new InterruptedException();
            return new File(track.trackId() + ".mp3");
        }
        public boolean quarantineInvalidSource() { return true; }
    }

    private static final class FakeLibrary implements IImportLibrary {
        final Set<String> blacklist = new HashSet<>();
        int publications;
        int exports;
        boolean failPublication;
        boolean failExport;
        boolean failLookup;
        boolean exists;
        final List<String> appended = new ArrayList<>();
        long lastExportedSync;
        Exception coverArtFailure;
        int coverArtChecks;
        List<ProviderTrack> enrichments = new ArrayList<>();
        List<String> enrichedPaths = new ArrayList<>();
        List<StoredTrack> published = List.of();
        public boolean blacklisted(ProviderTrack track) { return blacklist.contains(track.identity()); }
        public ExistingAudio existing(ProviderTrack track) { return null; }
        public String save(File file, ProviderTrack track, String url) { return "../Music/" + file.getName(); }
        public boolean append(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException {
            if (failLookup) throw new IOException("Drive disconnected");
            if (exists) tracks.stream()
                    .filter(track -> StoredTrack.DOWNLOADED.equals(track.status()) && !track.published())
                    .forEach(track -> appended.add(track.track().trackId()));
            return exists;
        }
        public void publish(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException {
            publications++;
            if (failPublication) throw new IOException("Provider unavailable");
            published = tracks.stream().filter(track -> StoredTrack.DOWNLOADED.equals(track.status())).toList();
            exists = true;
        }
        public void reconcileAudioIndex(IPlaylistStore store) throws IOException {
            exports++;
            if (failExport) throw new IOException("Export unavailable");
            List<StoredPlaylist> playlists = store.playlists();
            lastExportedSync = playlists.isEmpty() ? 0 : playlists.get(0).lastSyncedAt();
        }
        public void enrichCoverArt(ExistingAudio audio, ProviderTrack track,
                IAudioDownloader downloader, ICancellation stop) throws Exception {
            coverArtChecks++;
            if (coverArtFailure != null) throw coverArtFailure;
            enrichments.add(track);
            enrichedPaths.add(audio.path());
        }
    }
}
