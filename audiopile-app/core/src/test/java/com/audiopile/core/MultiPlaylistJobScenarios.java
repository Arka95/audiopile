package com.audiopile.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.importing.IPlaylistImporter;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.IStoreDatabases;
import com.audiopile.core.interfaces.ITextFiles;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.ImportProgress;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.stats.JobStatus;
import com.audiopile.core.store.CsvPlaylistStore;
import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/**
 * Offline scenarios of {@link MultiPlaylistImportJob} with fake providers, downloads and library, run through
 * the package-private wiring seam. Subclasses choose the developer switches and the databases: this module
 * runs them with both switches off, and {@code core-cli} with both on over real SQLite, where it adds the
 * checks of the recorded stats and staging rows. Each test builds its own source playlists and runs one job.
 */
public abstract class MultiPlaylistJobScenarios {
    protected static final String ONE = "https://music.amazon.in/playlists/ONE";
    protected static final String TWO = "https://music.amazon.in/playlists/TWO";
    protected static final String THREE = "https://music.amazon.in/playlists/THREE";
    protected static final String MISSING = "https://music.amazon.in/playlists/MISSING";
    protected static final ProviderTrack A = track("a");
    protected static final ProviderTrack B = track("b");
    protected static final ProviderTrack C = track("c");
    protected static final Duration STALE_AFTER = MultiPlaylistImportJob.STALE_AFTER;

    protected final MemoryFiles files = new MemoryFiles();
    protected final FakeLibrary library = new FakeLibrary();
    protected final FakeDownloader downloader = new FakeDownloader();
    private final Map<String, ProviderPlaylist> source = new HashMap<>();
    private Exception openFailure;
    /** Number of playlists the job processes at once; the default 1 keeps the scenarios deterministic. */
    protected int parallelism = 1;
    /** When set, every read waits until that many reads are in flight at once, proving they overlap. */
    protected volatile CountDownLatch readsInFlight;

    /** The databases the job gets from its host. */
    protected abstract IStoreDatabases databases();

    /** The developer switches of the job under test. */
    protected abstract DeveloperOptions developer();

    /** Asserts that the job left no staged rows behind; the default checks nothing (the staging is in memory). */
    protected void assertNoStagedRows() throws Exception {}

    @Test public void aTrackSharedByTwoPlaylistsIsDownloadedOnceAndPublishedInBoth() throws Exception {
        provide(ONE, "One", A, B);
        provide(TWO, "Two", B, C);

        MultiPlaylistImportJob.Report report = run(ONE, TWO);

        assertEquals(JobStatus.COMPLETED, report.status());
        assertEquals(3, report.tracksTotal());
        assertEquals(4, report.occurrences());
        assertEquals(3, report.downloaded());
        assertEquals(1, report.reused());
        assertEquals(0, report.failed());
        assertEquals(List.of(A.identity(), B.identity(), C.identity()), downloader.downloaded);
        assertEquals(Set.of("../Music/a.mp3", "../Music/b.mp3"), publishedPaths(ONE));
        assertEquals(Set.of("../Music/b.mp3", "../Music/c.mp3"), publishedPaths(TWO));
        try (IPlaylistStore store = new CsvPlaylistStore(files)) {
            assertTrue(store.tracks(ONE).stream().allMatch(StoredTrack::published));
            assertTrue(store.tracks(TWO).stream().allMatch(StoredTrack::published));
            assertTrue(store.playlist(ONE).lastSyncedAt() > 0 && store.playlist(TWO).lastSyncedAt() > 0);
        }
        assertNoStagedRows();
    }

    @Test public void aPlaylistThatCannotBeReadMakesTheJobPartialAndTheOthersComplete() throws Exception {
        provide(ONE, "One", A, B);

        MultiPlaylistImportJob.Report report = run(ONE, MISSING);

        assertEquals(JobStatus.PARTIAL, report.status());
        assertEquals(1, report.playlistsFailed());
        assertFalse(report.playlists().get(0).failed());
        assertEquals(MISSING, report.playlists().get(1).url());
        assertTrue(report.playlists().get(1).failed());
        assertEquals(2, report.downloaded());
        assertEquals(Set.of("../Music/a.mp3", "../Music/b.mp3"), publishedPaths(ONE));
        try (IPlaylistStore store = new CsvPlaylistStore(files)) {
            assertEquals(1, store.playlists().size());
        }
        assertNoStagedRows();
    }

    @Test public void aTrackThatFailsToDownloadMakesTheJobPartial() throws Exception {
        provide(ONE, "One", A, B);
        downloader.failIds.add("b");

        MultiPlaylistImportJob.Report report = run(ONE);

        assertEquals(JobStatus.PARTIAL, report.status());
        assertEquals(1, report.downloaded());
        assertEquals(1, report.failed());
        assertEquals(0, report.playlistsFailed());
        assertTrue(report.playlists().get(0).tracksFailed());
    }

    @Test public void duplicateLinksAreReadOnce() throws Exception {
        provide(ONE, "One", A);

        MultiPlaylistImportJob.Report report = run(ONE, ONE);

        assertEquals(1, report.playlists().size());
        assertEquals(1, report.occurrences());
    }

    @Test public void cancellationStillPublishesFinishedAudioAndLeavesNoStagedRows() throws Exception {
        provide(ONE, "One", A, B);
        provide(TWO, "Two", B, C);
        downloader.cancelId = "b";

        assertThrows(InterruptedException.class, () -> run(ONE, TWO));

        assertEquals(Set.of("../Music/a.mp3"), publishedPaths(ONE));
        assertNoStagedRows();
    }

    @Test public void anUnexpectedFailureIsRethrownAndLeavesNoStagedRows() throws Exception {
        provide(ONE, "One", A);
        openFailure = new IllegalStateException("boom", new IOException("disk gone"));

        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> run(ONE));

        assertSame(openFailure, failure);
        assertNoStagedRows();
    }

    @Test public void playlistsAreProcessedConcurrentlyAndASharedTrackIsFetchedOnce() throws Exception {
        provide(ONE, "One", A, B);
        provide(TWO, "Two", A, B);
        provide(THREE, "Three", C);
        parallelism = 3;
        readsInFlight = new CountDownLatch(3);

        MultiPlaylistImportJob.Report report = run(ONE, TWO, THREE);

        assertEquals(JobStatus.COMPLETED, report.status());
        assertEquals(3, report.tracksTotal());
        assertEquals(5, report.occurrences());
        assertEquals(3, report.downloaded());
        assertEquals(2, report.reused());
        assertEquals(3, downloader.downloaded.size());
        assertEquals(List.of(ONE, TWO, THREE), report.playlists().stream().map(outcome -> outcome.url()).toList());
        assertEquals(Set.of("../Music/a.mp3", "../Music/b.mp3"), publishedPaths(ONE));
        assertEquals(Set.of("../Music/a.mp3", "../Music/b.mp3"), publishedPaths(TWO));
        assertEquals(Set.of("../Music/c.mp3"), publishedPaths(THREE));
        assertNoStagedRows();
    }

    @Test public void aPlaylistThatFailsWhileOthersRunDoesNotStopThem() throws Exception {
        provide(ONE, "One", A);
        provide(TWO, "Two", B);
        parallelism = 3;

        MultiPlaylistImportJob.Report report = run(ONE, MISSING, TWO);

        assertEquals(JobStatus.PARTIAL, report.status());
        assertEquals(List.of(false, true, false), report.playlists().stream().map(outcome -> outcome.failed()).toList());
        assertEquals(2, report.downloaded());
        assertEquals(Set.of("../Music/b.mp3"), publishedPaths(TWO));
    }

    @Test public void aPlaylistWhosePublishedDocumentIsMissingFailsAloneAndTheOthersStillComplete() throws Exception {
        provide(ONE, "One", A);
        provide(TWO, "Two", B);
        provide(THREE, "Three", C);
        library.missingDocuments.add(ONE);
        parallelism = 3;

        MultiPlaylistImportJob.Report report = run(ONE, TWO, THREE);

        assertEquals(JobStatus.PARTIAL, report.status());
        assertEquals(List.of(true, false, false), report.playlists().stream().map(outcome -> outcome.failed()).toList());
        assertEquals(3, report.downloaded());
        assertEquals(Set.of("../Music/b.mp3"), publishedPaths(TWO));
        assertEquals(Set.of("../Music/c.mp3"), publishedPaths(THREE));
        assertNoStagedRows();
    }

    @Test public void publishingReportsTheJobTotalNotThePlaylistSize() throws Exception {
        provide(ONE, "One", A, B);
        provide(TWO, "Two", C);
        List<ImportProgress> updates = Collections.synchronizedList(new ArrayList<>());

        job(databases(), developer(), Clock.systemUTC(), STALE_AFTER)
                .run(List.of(ONE, TWO), () -> {}, updates::add, event -> {});

        List<Integer> totals = updates.stream().filter(update -> "updating_playlists".equals(update.stage()))
                .map(ImportProgress::total).toList();
        assertEquals(List.of(2, 3), totals);
    }

    @Test public void everyUpdateCarriesTheJobsPlaylistCountsAndAFailedPlaylistCountsAsFinished() throws Exception {
        provide(ONE, "One", A);
        provide(TWO, "Two", B);
        List<ImportProgress> updates = Collections.synchronizedList(new ArrayList<>());

        job(databases(), developer(), Clock.systemUTC(), STALE_AFTER)
                .run(List.of(ONE, MISSING, TWO), () -> {}, updates::add, event -> {});

        List<Integer> finished = updates.stream().map(ImportProgress::playlistsFinished).toList();
        assertTrue(updates.stream().allMatch(update -> update.playlistsTotal() == 3));
        assertEquals(finished.stream().sorted().toList(), finished);
        assertEquals(3, finished.get(finished.size() - 1).intValue());
        assertTrue(updates.stream().filter(update -> "reading_playlist".equals(update.stage()))
                .allMatch(update -> update.attempt() == 0 && update.title().startsWith("https://")));
    }

    @Test public void syncingAnUnchangedPlaylistWritesNoTrackRows() throws Exception {
        provide(ONE, "One", A, B, C);
        run(ONE);
        int writesAfterFirstSync = files.writes(CsvPlaylistStore.TRACK_FILE);

        MultiPlaylistImportJob.Report report = run(ONE);

        assertEquals(3, report.reused());
        assertEquals(writesAfterFirstSync, files.writes(CsvPlaylistStore.TRACK_FILE));
    }

    @Test public void aJobWithoutLinksIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> run());
    }

    /** Registers a playlist the fake provider can read. */
    protected final void provide(String url, String name, ProviderTrack... tracks) {
        source.put(url, new ProviderPlaylist(url, name, List.of(tracks), true, tracks.length));
    }

    /** Makes opening the run's resources fail with {@code failure}. */
    protected final void failOpeningWith(Exception failure) {
        openFailure = failure;
    }

    /** Runs a job with this fixture's databases and switches and the system clock. */
    protected final MultiPlaylistImportJob.Report run(String... urls) throws Exception {
        return job(databases(), developer(), Clock.systemUTC(), STALE_AFTER)
                .run(List.of(urls), () -> {}, progress -> {}, event -> {});
    }

    /** Builds a job over the fake wiring with the given databases, switches, clock and stale-job threshold. */
    protected final MultiPlaylistImportJob job(IStoreDatabases databases, DeveloperOptions developer, Clock clock,
            Duration staleAfter) {
        PlaylistImportJob.Host host = new PlaylistImportJob.Host(null, databases,
                PlaylistImportJob.Host.NO_BROWSER, null);
        PlaylistImportJob.Options options = new PlaylistImportJob.Options(
                new AudioSettings(AudioFormat.M4A, 192, false), parallelism, false);
        IPlaylistImporter importer = (link, stop) -> {
            ProviderPlaylist playlist = source.get(link.url());
            if (playlist == null) throw ImportFailure.sourceFormatChanged("The playlist could not be read.");
            CountDownLatch overlap = readsInFlight;
            if (overlap != null) {
                overlap.countDown();
                if (!overlap.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("The reads did not overlap.");
            }
            return playlist;
        };
        IAudioDownloaderFactory downloaders = new IAudioDownloaderFactory() {
            public IAudioDownloader open(ProviderTrack track, java.util.function.IntConsumer progress) {
                return downloader;
            }
            public void cancel() {}
        };
        RunWiring.IFactory wiring = (cancellation, metrics) -> {
            if (openFailure != null) throw openFailure;
            return new RunWiring(new CsvPlaylistStore(files), importer, downloaders, library, () -> {});
        };
        return new MultiPlaylistImportJob(host, options, developer, wiring, clock, staleAfter);
    }

    /** The Audio paths of the Tracks that were last published to the playlist. */
    protected final Set<String> publishedPaths(String playlistUrl) {
        Set<String> paths = new HashSet<>();
        for (StoredTrack track : library.published.getOrDefault(playlistUrl, List.of())) paths.add(track.localPath());
        return paths;
    }

    protected static ProviderTrack track(String id) {
        return new ProviderTrack(id, "Song " + id, "Artist", "Album", 1, 120, "");
    }

    /** In-memory {@link ITextFiles}. */
    public static final class MemoryFiles implements ITextFiles {
        private final Map<String, String> content = new HashMap<>();
        private final Map<String, Integer> writes = new HashMap<>();
        public synchronized String read(String name) { return content.getOrDefault(name, ""); }
        public synchronized void write(String name, String text) {
            content.put(name, text);
            writes.merge(name, 1, Integer::sum);
        }
        /** Returns how many times the named file was written. */
        public synchronized int writes(String name) { return writes.getOrDefault(name, 0); }
    }

    /** Downloader that succeeds for every Track except those configured to fail or cancel. */
    public static final class FakeDownloader implements IAudioDownloader {
        public final List<String> downloaded = Collections.synchronizedList(new ArrayList<>());
        public final Set<String> failIds = Collections.synchronizedSet(new HashSet<>());
        public volatile String cancelId = "";
        public final AtomicInteger attempts = new AtomicInteger();

        public String search(ProviderTrack track, int variant, Set<String> excluded) { return "link-" + variant; }

        public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
            attempts.incrementAndGet();
            if (track.trackId().equals(cancelId)) throw new InterruptedException();
            if (failIds.contains(track.trackId())) throw new IllegalArgumentException("Invalid input");
            downloaded.add(track.identity());
            return new File(track.trackId() + ".mp3");
        }

        public boolean quarantineInvalidSource() { return false; }
    }

    /** Library that records what was published per playlist and keeps no files. */
    public static final class FakeLibrary implements IImportLibrary {
        public final Map<String, List<StoredTrack>> published = Collections.synchronizedMap(new HashMap<>());
        /** Source links of the playlists whose previously published document is reported as missing. */
        public final Set<String> missingDocuments = Collections.synchronizedSet(new HashSet<>());

        public boolean blacklisted(ProviderTrack track) { return false; }
        public ExistingAudio existing(ProviderTrack track) { return null; }
        public String save(File file, ProviderTrack track, String url) { return "../Music/" + file.getName(); }
        public String existingPlaylist(StoredPlaylist playlist) throws IOException {
            if (missingDocuments.contains(playlist.url())) {
                throw new IOException("The previously published playlist is unavailable.");
            }
            return playlist.documentUri();
        }
        public String publish(StoredPlaylist playlist, List<StoredTrack> tracks) {
            published.put(playlist.url(),
                    tracks.stream().filter(track -> StoredTrack.DOWNLOADED.equals(track.status())).toList());
            return "document-" + playlist.name();
        }
        public void reconcileAudioIndex(IPlaylistStore store) {}
        public void enrichCoverArt(ExistingAudio audio, ProviderTrack track, IAudioDownloader downloader,
                ICancellation stop) {}
    }
}
