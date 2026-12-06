package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.*;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.importing.providers.amazon.AmazonLinks;
import com.audiopile.app.importing.providers.spotify.SpotifyPlaylistImporter;
import com.audiopile.app.importing.providers.spotify.SpotifyPlaylistImporterTest;
import com.audiopile.app.importing.providers.youtube.YouTubePlaylistImporter;
import com.audiopile.app.importing.providers.youtube.YouTubePlaylistImporterTest;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.*;

import static org.junit.Assert.*;

/** Offline pipeline behavior with in-memory persistence and fake source/download/storage effects. */
public class ImportWorkflowTest {
    private static final String URL = "https://music.amazon.in/playlists/ONE";
    private static final RemoteTrack FIRST = track("A", 1);
    private static final RemoteTrack SECOND = track("B", 2);

    @Test public void borrowedDownloaderRemainsUsableAcrossGroupsAndRuns() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            class Stateful implements ImportWorkflow.Downloader {
                boolean closed;
                int searches;
                public String search(RemoteTrack track, int variant, Set<String> excluded) {
                    if (closed) throw new IllegalStateException("closed");
                    searches++;
                    return "video";
                }
                public File download(RemoteTrack track, String url, boolean fresh) {
                    if (closed) throw new IllegalStateException("closed");
                    return new File(track.songId() + ".mp3");
                }
                public boolean quarantineInvalidSource() { return false; }
                public void close() { closed = true; }
            }
            Stateful downloader = new Stateful();
            PlaylistImport importer = (playlist, stop) ->
                    new RemotePlaylist(playlist, "Playlist", List.of(FIRST, SECOND), true, 2);
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new SongRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("borrowed"));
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
        try (CatalogStore store = new CsvCatalogStore(files)) {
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
            assertTrue(store.songs(URL).stream().allMatch(CatalogSong::published));
            assertTrue(store.playlist(URL).lastSyncedAt() > 0);
            assertEquals(store.playlist(URL).lastSyncedAt(), library.lastExportedSync);
        }
        try (CatalogStore reloaded = new CsvCatalogStore(files)) {
            assertEquals(2, reloaded.songs(URL).size());
            assertTrue(reloaded.songs(URL).stream().allMatch(song -> CatalogSong.DOWNLOADED.equals(song.status())));
            assertTrue(reloaded.playlist(URL).lastSyncedAt() > 0);
        }
    }

    @Test public void failuresDoNotPreventSuccessfulSongsFromBeingPublished() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            store.putPlaylist(new CatalogPlaylist(URL, "Playlist", "", true, 2, 0).withLastSyncedAt(123));
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.failSecond = true;
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(1, report.downloaded());
            assertEquals(1, report.failed());
            assertEquals(1, library.published.size());
            assertEquals("invalid_input", store.songs(URL).get(1).errorCode());
            assertEquals(123, store.playlist(URL).lastSyncedAt());
        }
    }

    @Test public void cancellationFinalizesAlreadyCommittedSongs() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.cancelSecond = true;
            assertThrows(InterruptedException.class, () -> workflow(store, library, downloader,
                    List.of(FIRST, SECOND), () -> {}).run(URL, false));
            assertEquals(1, library.publications);
            assertEquals(1, library.exports);
            assertTrue(store.songs(URL).get(0).published());
            assertFalse(store.songs(URL).get(1).published());
            assertEquals(0, store.playlist(URL).lastSyncedAt());
        }
    }

    @Test public void spotifyImporterUsesTheSameTypedActionChain() throws Exception {
        String sourceUrl = SpotifyPlaylistImporterTest.URL;
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            PlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) ->
                    SpotifyPlaylistImporterTest.page(1,
                            SpotifyPlaylistImporterTest.item(SpotifyPlaylistImporterTest.FIRST)));
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportMetrics metrics = new ImportMetrics("typed-run");
            ImportWorkflow workflow = new ImportWorkflow(store, new PlaylistImporterRegistry(List.of(importer)),
                    downloader, library, new SongRetryHandler(delay -> {}), () -> {}, progress -> {}, metrics);
            ImportWorkflow.Report result = workflow.run(new ImportContracts.Request(
                    new Playlist(sourceUrl + "?si=share"), false));
            assertEquals(1, result.downloaded());
            assertEquals(1, result.publication().newlyPublished());
            assertEquals(sourceUrl, result.publication().playlist().orElseThrow().url());
            assertEquals(1, library.exports);
            assertTrue(store.songs(sourceUrl).get(0).published());
            assertTrue(metrics.spans().keySet().containsAll(
                    List.of("import_playlist", "download_songs", "publish_playlists")));
        }
    }

    @Test public void exposedSpotifyTracksArePublishedWithoutLosingTheSourceTotal() throws Exception {
        String sourceUrl = SpotifyPlaylistImporterTest.URL;
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            PlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) -> {
                if (url.contains("/embed/")) throw new IOException("Unavailable");
                return SpotifyPlaylistImporterTest.page(5,
                        SpotifyPlaylistImporterTest.item(SpotifyPlaylistImporterTest.FIRST));
            });
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new SongRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("limited"));
            ImportWorkflow.Report result = workflow.run(sourceUrl, false);
            assertEquals(1, result.total());
            assertEquals(1, result.downloaded());
            assertEquals(5, result.expectedCount());
            assertFalse(result.countVerified());
            assertEquals(1, library.publications);
            assertEquals(5, store.playlist(sourceUrl).expectedCount());
            assertTrue(store.songs(sourceUrl).get(0).published());
        }
    }

    @Test public void youtubeImporterRefreshReusesAudioThroughTheSameTypedActionChain() throws Exception {
        String sourceUrl = YouTubePlaylistImporterTest.URL;
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            PlaylistImporter importer = new YouTubePlaylistImporter((playlist, stop) ->
                    YouTubePlaylistImporterTest.page(playlist, 5,
                            YouTubePlaylistImporterTest.video(YouTubePlaylistImporterTest.FIRST)));
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, new PlaylistImporterRegistry(List.of(importer)),
                    downloader, library, new SongRetryHandler(delay -> {}), () -> {}, progress -> {},
                    new ImportMetrics("youtube-run"));
            ImportWorkflow.Report result = workflow.run(YouTubePlaylistImporterTest.MUSIC_URL, false);
            assertEquals(1, result.downloaded());
            assertEquals(5, result.expectedCount());
            assertFalse(result.countVerified());
            assertEquals(PlaylistType.YOUTUBE, store.playlist(sourceUrl).type());
            assertTrue(store.songs(sourceUrl).get(0).published());
            assertEquals(1, library.publications);
            assertEquals(1, workflow.run(sourceUrl, false).reused());
            assertEquals(1, downloader.downloads);
            assertEquals(1, store.songs(sourceUrl).size());
        }
    }

    @Test public void invalidImporterOutputCannotReachDownloads() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            PlaylistImporter importer = new PlaylistImporter(PlaylistType.AMAZON) {
                protected String canonicalUrl(String url) { return AmazonLinks.canonical(url); }
                protected RemotePlaylist extract(Playlist playlist, SongRetryHandler.Cancellation stop) {
                    return new RemotePlaylist("https://music.amazon.in/playlists/WRONG",
                            "Wrong", List.of(FIRST), true, 1);
                }
            };
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new SongRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("invalid"));
            ImportFailure failure = assertThrows(ImportFailure.class, () -> workflow.run(URL, false));
            assertEquals(ImportFailure.Code.INVALID_INPUT, failure.code());
            assertEquals(0, downloader.downloads);
            assertEquals(1, library.exports);
            assertTrue(store.playlists().isEmpty());
        }
    }

    @Test public void formatFailureDoesNotRetryOrAppendTracksToAnExistingPlaylist() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            CatalogPlaylist existing = new CatalogPlaylist(URL, "Existing", "", true, 1, 0);
            CatalogSong song = CatalogSong.pending("existing", URL, FIRST);
            store.putPlaylist(existing);
            store.putSong(song);
            java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
            PlaylistImport importer = (playlist, stop) -> {
                reads.incrementAndGet();
                throw ImportFailure.sourceFormatChanged("The source data could not be parsed.");
            };
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow workflow = new ImportWorkflow(store, importer, downloader, library,
                    new SongRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("format"));
            ImportFailure failure = assertThrows(ImportFailure.class, () -> workflow.run(URL, false));
            assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, failure.code());
            assertEquals(1, reads.get());
            assertEquals(0, downloader.downloads);
            assertEquals(existing, store.playlist(URL));
            assertEquals(List.of(song), store.songs(URL));
            assertEquals(1, library.exports);
        }
    }

    @Test public void cancellationRetainsItsCauseWhenMandatoryPublicationAlsoFails() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            library.failPublication = true;
            FakeDownloader downloader = new FakeDownloader();
            downloader.cancelSecond = true;
            InterruptedException failure = assertThrows(InterruptedException.class,
                    () -> workflow(store, library, downloader, List.of(FIRST, SECOND), () -> {}).run(URL, false));
            assertEquals(1, failure.getSuppressed().length);
            assertTrue(failure.getSuppressed()[0] instanceof IOException);
            assertEquals(1, library.exports);
            assertFalse(store.songs(URL).get(0).published());
            assertEquals(0, store.playlist(URL).lastSyncedAt());
        }
    }

    @Test public void publicationFailureRecoversWithoutRedownloading() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            library.failPublication = true;
            assertThrows(IOException.class, () -> workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false));
            assertFalse(store.songs(URL).get(0).published());
            library.failPublication = false;
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, true);
            assertEquals(1, downloader.downloads);
            assertTrue(store.songs(URL).get(0).published());
            assertTrue(store.playlist(URL).lastSyncedAt() > 0);
        }
    }

    @Test public void retryRecoversAnExistingFileWithoutPublishingAnotherPlaylist() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            library.existingDocument = "recovered-document";
            workflow(store, library, new FakeDownloader(), List.of(FIRST), () -> {}).run(URL, false);
            assertEquals(0, library.publications);
            assertEquals("recovered-document", store.playlist(URL).documentUri());
            assertTrue(store.songs(URL).get(0).published());
        }
    }

    @Test public void unavailablePlaylistLookupDoesNotCreateAnotherFile() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            library.failLookup = true;
            assertThrows(IOException.class, () -> workflow(store, library, new FakeDownloader(),
                    List.of(FIRST), () -> {}).run(URL, false));
            assertEquals(0, library.publications);
            assertTrue(store.playlist(URL).documentUri().isBlank());
            assertFalse(store.songs(URL).get(0).published());
        }
    }

    @Test public void failedExportRetainsLastSuccessfulSyncAndRetryAdvancesItWithoutRedownloading() throws Exception {
        MemoryFiles files = new MemoryFiles();
        try (CatalogStore store = new CsvCatalogStore(files)) {
            store.putPlaylist(new CatalogPlaylist(URL, "Playlist", "", true, 1, 0).withLastSyncedAt(123));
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
        try (CatalogStore reopened = new CsvCatalogStore(files)) {
            assertTrue(reopened.playlist(URL).lastSyncedAt() > 123);
        }
    }

    @Test public void repeatedOccurrencesDownloadOnceAndKeepBothMemberships() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(FIRST, FIRST), () -> {}).run(URL, false);
            assertEquals(1, report.downloaded());
            assertEquals(1, report.reused());
            assertEquals(1, downloader.downloads);
            assertEquals(2, library.published.size());
            workflow(store, library, downloader, List.of(FIRST, FIRST), () -> {}).run(URL, false);
            assertEquals(2, store.songs(URL).size());
            assertEquals(1, downloader.downloads);
        }
    }

    @Test public void refreshingAPlaylistDownloadsOnlyNewSongs() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            assertEquals(1, downloader.downloads);

            ImportWorkflow.Report refreshed = workflow(store, library, downloader,
                    List.of(FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(1, refreshed.downloaded());
            assertEquals(1, refreshed.reused());
            assertEquals(2, downloader.downloads);
            assertEquals(2, store.songs(URL).size());
            assertEquals(1, library.published.size());
            assertEquals(1, library.publications);
            assertEquals(0, refreshed.publication().newlyPublished());

            workflow(store, library, downloader, List.of(FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(2, downloader.downloads);
            assertEquals(2, store.songs(URL).size());
        }
    }

    @Test public void deletedBlacklistedSongsStayExcludedAcrossSourceRefreshAndOtherPlaylists() throws Exception {
        MemoryFiles files = new MemoryFiles();
        FakeLibrary library = new FakeLibrary();
        FakeDownloader downloader = new FakeDownloader();
        try (CatalogStore store = new CsvCatalogStore(files)) {
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            store.deleteSong(store.songs(URL).get(0).key());
        }
        library.blacklist.add(FIRST.identity());
        try (CatalogStore store = new CsvCatalogStore(files)) {
            ImportWorkflow.Report result = workflow(store, library, downloader,
                    List.of(FIRST, FIRST, SECOND), () -> {}).run(URL, false);
            assertEquals(1, result.total());
            assertEquals(1, result.downloaded());
            assertEquals(2, downloader.downloads);
            assertEquals(List.of(SECOND.identity()),
                    store.songs(URL).stream().map(song -> song.track().identity()).toList());
            assertEquals(1, library.publications);
            String other = "https://music.amazon.in/playlists/OTHER";
            ImportWorkflow otherPlaylist = new ImportWorkflow(store,
                    (playlist, stop) -> new RemotePlaylist(playlist, "Other playlist", List.of(FIRST), true, 1),
                    downloader, library, new SongRetryHandler(delay -> {}), () -> {},
                    progress -> {}, new ImportMetrics("other"));
            assertEquals(0, otherPlaylist.run(other, false).total());
            assertTrue(store.songs(other).isEmpty());
            assertEquals(2, downloader.downloads);
        }
    }

    @Test public void retryPrunesExistingExcludedCheckpointsBeforeOpeningADownloader() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            store.putPlaylist(new CatalogPlaylist(URL, "Playlist", "", true, 1, 0));
            store.putSong(CatalogSong.pending("blocked", URL, FIRST));
            FakeLibrary library = new FakeLibrary();
            library.blacklist.add(FIRST.identity());
            ImportWorkflow workflow = new ImportWorkflow(store,
                    (playlist, stop) -> { throw new AssertionError("Retry should use the saved catalog"); },
                    (track, percent) -> { throw new AssertionError("Excluded songs must not open a downloader"); },
                    1, library, new SongRetryHandler(delay -> {}), () -> {}, progress -> {}, new ImportMetrics("retry"));
            assertEquals(0, workflow.run(URL, true).total());
            assertTrue(store.songs(URL).isEmpty());
        }
    }

    @Test(timeout = 5000) public void parallelIdentitiesReuseDuplicatesAndPersistEverySuccessfulOccurrence() throws Exception {
        MemoryFiles files = new MemoryFiles();
        java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.atomic.AtomicInteger downloads = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger closes = new java.util.concurrent.atomic.AtomicInteger();
        try (CatalogStore store = new CsvCatalogStore(files)) {
            FakeLibrary library = new FakeLibrary();
            ImportWorkflow.DownloaderFactory factory = (track, percent) -> new ImportWorkflow.Downloader() {
                public String search(RemoteTrack item, int variant, Set<String> excluded) { return "video"; }
                public File download(RemoteTrack item, String url, boolean fresh) throws Exception {
                    downloads.incrementAndGet();
                    started.countDown();
                    assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
                    percent.accept(100);
                    return new File(item.songId() + ".mp3");
                }
                public boolean quarantineInvalidSource() { return false; }
                public void close() { closes.incrementAndGet(); }
            };
            ImportWorkflow workflow = new ImportWorkflow(store,
                    (playlist, stop) -> new RemotePlaylist(playlist, "Playlist", List.of(FIRST, FIRST, SECOND), true, 3),
                    factory, 3, library, new SongRetryHandler(delay -> {}), () -> {},
                    progress -> {}, new ImportMetrics("parallel-run"));
            ImportWorkflow.Report result = workflow.run(URL, false);
            assertEquals(2, result.downloaded());
            assertEquals(1, result.reused());
            assertEquals(0, result.failed());
            assertEquals(2, downloads.get());
            assertEquals(2, closes.get());
            assertEquals(3, library.published.size());
        }
        try (CatalogStore reloaded = new CsvCatalogStore(files)) {
            assertEquals(3, reloaded.songs(URL).size());
            assertTrue(reloaded.songs(URL).stream().allMatch(CatalogSong::published));
        }
    }

    @Test public void resumeDoesNotResetAttemptBudget() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            store.putPlaylist(new CatalogPlaylist(URL, "Playlist", "", true, 1, 0));
            CatalogSong song = CatalogSong.pending("key", URL, FIRST);
            for (int attempt = 0; attempt < 3; attempt++) song = song.beginAttempt("run");
            store.putSong(song);
            FakeDownloader downloader = new FakeDownloader();
            ImportWorkflow.Report report = workflow(store, new FakeLibrary(), downloader,
                    List.of(FIRST), () -> {}).run(URL, true);
            assertEquals(0, downloader.downloads);
            assertEquals(1, report.failed());
            assertEquals(3, store.songs(URL).get(0).attempts());
        }
    }

    @Test public void publicationPreservesEditsAndCountsDuplicatePendingOccurrences() {
        CatalogSong first = CatalogSong.pending("1", URL, FIRST).completed("url", "../Music/A.mp3").markPublished();
        CatalogSong repeated = CatalogSong.pending("2", URL, FIRST).completed("url", "../Music/A.mp3");
        PlaylistEntry custom = new PlaylistEntry("../Music/custom.mp3", "Local edit", "Owner", 90);
        List<PlaylistEntry> result = PlaylistPublication.appendMissing(List.of(custom), List.of(first, repeated));
        assertSame(custom, result.get(0));
        assertEquals(2, result.size());
        assertEquals("../Music/A.mp3", result.get(1).getPath());
        assertEquals(2, PlaylistPublication.appendMissing(result, List.of(first, repeated)).size());
    }

    private static ImportWorkflow workflow(CatalogStore store, FakeLibrary library,
            FakeDownloader downloader, List<RemoteTrack> tracks, SongRetryHandler.Cancellation cancellation) {
        return new ImportWorkflow(store, (playlist, stop) -> new RemotePlaylist(playlist, "Playlist", tracks, true, tracks.size()),
                downloader, library, new SongRetryHandler(delay -> {}), cancellation,
                progress -> {}, new ImportMetrics("run"));
    }

    @Test public void artworkDisabledReusesSongsWithoutCoverChecksOrRewrites() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            RemoteTrack track = FIRST.withArtwork("https://images.example/song.jpg", "");
            workflow(store, library, downloader, List.of(track), () -> {}).run(URL, false);
            CatalogSong previous = store.songs(URL).get(0);
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(track), () -> {}).run(URL, false);
            assertEquals(1, report.reused());
            assertEquals(0, report.downloaded());
            assertEquals(1, downloader.downloads);
            assertEquals(0, library.artworkChecks);
            assertEquals(previous, store.songs(URL).get(0));
        }
    }

    @Test public void syncRefreshesArtworkOnCompletedOccurrencesWithoutRedownloadingOrResettingThem() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.artworkEnabled = true;
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            CatalogSong previous = store.songs(URL).get(0);
            RemoteTrack refreshed = FIRST.withArtwork("https://images.example/song.jpg",
                    "https://images.example/playlist.jpg");
            ImportWorkflow.Report report = workflow(store, library, downloader,
                    List.of(refreshed), () -> {}).run(URL, false);
            CatalogSong updated = store.songs(URL).get(0);
            assertEquals(1, report.reused());
            assertEquals(1, downloader.downloads);
            assertEquals(previous.withArtwork(refreshed), updated);
            assertEquals(List.of(refreshed), library.enrichments);
            assertEquals(List.of(previous.localPath()), library.enrichedPaths);
        }
    }

    @Test public void optionalArtworkFailureKeepsDownloadedAudioAndCancellationStillFinalizes() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            FakeLibrary library = new FakeLibrary();
            FakeDownloader downloader = new FakeDownloader();
            downloader.artworkEnabled = true;
            workflow(store, library, downloader, List.of(FIRST), () -> {}).run(URL, false);
            library.artworkFailure = new IOException("Unavailable image");
            assertEquals(1, workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false).reused());
            assertEquals(CatalogSong.DOWNLOADED, store.songs(URL).get(0).status());
            library.artworkFailure = new InterruptedException();
            assertThrows(InterruptedException.class, () -> workflow(store, library, downloader,
                    List.of(FIRST), () -> {}).run(URL, false));
            assertEquals(1, downloader.downloads);
            assertEquals(3, library.exports);
            assertEquals(1, library.publications);
        }
    }

    @Test public void factoryFailurePreservesCloseAndCancellationErrors() throws Exception {
        try (CatalogStore store = new CsvCatalogStore(new MemoryFiles())) {
            IOException closeFailure = new IOException("close");
            IllegalStateException cancelFailure = new IllegalStateException("cancel");
            ImportWorkflow.DownloaderFactory factory = new ImportWorkflow.DownloaderFactory() {
                public ImportWorkflow.Downloader open(RemoteTrack track, java.util.function.IntConsumer progress) {
                    return new ImportWorkflow.Downloader() {
                        public String search(RemoteTrack item, int variant, Set<String> excluded)
                                throws InterruptedException { throw new InterruptedException(); }
                        public File download(RemoteTrack item, String url, boolean fresh) { return null; }
                        public boolean quarantineInvalidSource() { return false; }
                        public void close() throws IOException { throw closeFailure; }
                    };
                }
                public void cancel() { throw cancelFailure; }
            };
            ImportWorkflow workflow = new ImportWorkflow(store,
                    (playlist, stop) -> new RemotePlaylist(playlist, "Playlist", List.of(FIRST), true, 1),
                    factory, 1, new FakeLibrary(), new SongRetryHandler(delay -> {}), () -> {},
                    progress -> {}, new ImportMetrics("failure"));
            InterruptedException failure = assertThrows(InterruptedException.class, () -> workflow.run(URL, false));
            assertArrayEquals(new Throwable[]{closeFailure, cancelFailure}, failure.getSuppressed());
        }
    }

    private static RemoteTrack track(String id, int position) {
        return new RemoteTrack(id, "Song " + id, "Artist", "Album", position, 120, "");
    }

    private static final class MemoryFiles implements CsvCatalogStore.Files {
        private final Map<String, String> content = new HashMap<>();
        public String read(String name) { return content.getOrDefault(name, ""); }
        public void write(String name, String text) { content.put(name, text); }
    }

    private static final class FakeDownloader implements ImportWorkflow.Downloader {
        int downloads;
        int audioFallbacks;
        boolean ageBlock;
        boolean failSecond;
        boolean cancelSecond;
        boolean artworkEnabled;
        public boolean artworkEnabled() { return artworkEnabled; }
        public String search(RemoteTrack track, int variant, Set<String> excluded) {
            if (variant > 0) { audioFallbacks++; assertFalse(excluded.isEmpty()); }
            return variant > 0 ? "audio" : "video";
        }
        public File download(RemoteTrack track, String url, boolean fresh) throws Exception {
            downloads++;
            if (ageBlock && downloads == 1) throw new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, 401, "Age blocked");
            if (track.songId().equals("B") && failSecond) throw new IllegalArgumentException("Invalid input");
            if (track.songId().equals("B") && cancelSecond) throw new InterruptedException();
            return new File(track.songId() + ".mp3");
        }
        public boolean quarantineInvalidSource() { return true; }
    }

    private static final class FakeLibrary implements ImportWorkflow.Library {
        final Set<String> blacklist = new HashSet<>();
        int publications;
        int exports;
        boolean failPublication;
        boolean failExport;
        boolean failLookup;
        String existingDocument = "";
        long lastExportedSync;
        Exception artworkFailure;
        int artworkChecks;
        List<RemoteTrack> enrichments = new ArrayList<>();
        List<String> enrichedPaths = new ArrayList<>();
        List<CatalogSong> published = List.of();
        public boolean blacklisted(RemoteTrack track) { return blacklist.contains(track.identity()); }
        public ImportWorkflow.ExistingAudio existing(RemoteTrack track) { return null; }
        public String save(File file, RemoteTrack track, String url) { return "../Music/" + file.getName(); }
        public String existingPlaylist(CatalogPlaylist playlist) throws IOException {
            if (failLookup) throw new IOException("Drive disconnected");
            return playlist.documentUri().isBlank() ? existingDocument : playlist.documentUri();
        }
        public String publish(CatalogPlaylist playlist, List<CatalogSong> songs) throws IOException {
            publications++;
            if (failPublication) throw new IOException("Provider unavailable");
            published = songs.stream().filter(song -> CatalogSong.DOWNLOADED.equals(song.status())).toList();
            return "document";
        }
        public void exportMetadata(CatalogStore store) throws IOException {
            exports++;
            if (failExport) throw new IOException("Export unavailable");
            List<CatalogPlaylist> playlists = store.playlists();
            lastExportedSync = playlists.isEmpty() ? 0 : playlists.get(0).lastSyncedAt();
        }
        public void enrichArtwork(ImportWorkflow.ExistingAudio audio, RemoteTrack track,
                ImportWorkflow.Downloader downloader, SongRetryHandler.Cancellation stop) throws Exception {
            artworkChecks++;
            if (artworkFailure != null) throw artworkFailure;
            enrichments.add(track);
            enrichedPaths.add(audio.path());
        }
    }
}
