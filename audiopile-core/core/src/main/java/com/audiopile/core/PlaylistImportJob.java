package com.audiopile.core;

import com.audiopile.core.downloader.WorkFolders;
import com.audiopile.core.downloader.YouTubeAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.HttpPlaylistPageReader;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.importing.IPlaylistImporter;
import com.audiopile.core.importing.PlaylistImporterRegistry;
import com.audiopile.core.importing.RemoteStoreRefresh;
import com.audiopile.core.importing.providers.amazon.AmazonPlaylistImporter;
import com.audiopile.core.importing.providers.apple.AppleMusicLinks;
import com.audiopile.core.importing.providers.apple.AppleMusicPlaylistImporter;
import com.audiopile.core.importing.providers.spotify.SpotifyLinks;
import com.audiopile.core.importing.providers.spotify.SpotifyPlaylistImporter;
import com.audiopile.core.importing.providers.youtube.YouTubePlaylistImporter;
import com.audiopile.core.interfaces.IBrowserSession;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.interfaces.IStoreDatabases;
import com.audiopile.core.library.ImportLibrary;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.store.CsvPlaylistStore;
import com.audiopile.core.store.InvalidStoreException;
import com.audiopile.core.store.TrackBlacklist;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.function.Consumer;

/**
 * Imports one playlist link into a library: reads the playlist, downloads and tags its audio,
 * records it in the store and publishes the M3U file.
 *
 * <p>This is the single entry point hosts use. It wires the provider importers, the downloader,
 * the playlist store and the library together; the host only supplies {@link Host} and {@link Options}.
 */
public final class PlaylistImportJob {
    /** What the host platform provides. Hosts without a browser pass {@link Host#NO_BROWSER}. */
    public record Host(ILibraryRoot root, IStoreDatabases databases,
                       IBrowserSession.IFactory browsers, File workDirectory) {
        /** Rejects Amazon Music playlists, which can only be read through a browser. */
        public static final IBrowserSession.IFactory NO_BROWSER = navigationAllowed -> {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1,
                    "Amazon Music playlists need a browser, which this host does not provide.");
        };

        /** Fails fast when no browser factory is supplied, so a host cannot silently lose Amazon Music support. */
        public Host {
            Objects.requireNonNull(browsers, "browsers");
        }
    }

    /** Per-run choices: Audio settings (format, bitrate, CoverArt), download parallelism, and whether to retry only previously failed Tracks. */
    public record Options(AudioSettings audio, int parallelDownloads, boolean retryOnly) {}

    // One lock object per library root, shared by every job in this process and handed to ImportLibrary so concurrent jobs on the same library coordinate.
    private static final ConcurrentMap<String, Object> LOCKS = new ConcurrentHashMap<>();

    private final Host host;
    private final Options options;

    /** Keep the host services and per-run options; no work happens until {@link #run}, so one job can be reused for several links. */
    public PlaylistImportJob(Host host, Options options) {
        this.host = host;
        this.options = options;
    }

    /**
     * Runs the import for {@code url} and returns the workflow report.
     *
     * @param cancellation checked between steps; throws {@link InterruptedException} to stop the run
     * @param progress receives progress updates from the workflow
     * @param metricEvents receives timing events for each measured stage
     */
    public ImportWorkflow.Report run(String url, ICancellation cancellation,
            IProgressListener progress, Consumer<ImportMetrics.Event> metricEvents) throws Exception {
        return run(url, cancellation, progress, new ImportMetrics(UUID.randomUUID().toString(), metricEvents));
    }

    /**
     * Same as {@link #run(String, ICancellation, IProgressListener, Consumer)} but records timings into a
     * caller-owned {@link ImportMetrics}, so the host can take a {@link ImportMetrics#snapshot()} afterwards
     * (also after a failed run) and choose the run id that scopes the per-Track attempt checkpoints.
     */
    public ImportWorkflow.Report run(String url, ICancellation cancellation,
            IProgressListener progress, ImportMetrics metrics) throws Exception {
        try (RunWiring wiring = open(cancellation, metrics)) {
            ImportWorkflow workflow = new ImportWorkflow(wiring.store(), wiring.importer(), wiring.downloaders(),
                    options.parallelDownloads(), wiring.library(), new DownloadRetryHandler(), cancellation,
                    progress, metrics);
            return workflow.run(url, options.retryOnly());
        } catch (InvalidStoreException invalid) {
            throw invalidStoreFailure();
        }
    }

    /**
     * Opens everything a run needs, in order: removes work folders an ended process left behind, opens the CSV Store,
     * then creates the downloader factory, the library and the provider registry. If a later step fails, the Store is
     * closed again. The caller closes the result; it may throw {@link InvalidStoreException} when the Store's CSV files are invalid.
     */
    RunWiring open(ICancellation cancellation, ImportMetrics metrics) throws Exception {
        WorkFolders.deleteAbandoned(host.workDirectory(), System.currentTimeMillis());
        IPlaylistStore store = metrics.measure("store_open", () -> new CsvPlaylistStore(host.root().csvFiles()));
        try {
            YouTubeAudioDownloaderFactory downloaders = new YouTubeAudioDownloaderFactory(
                    host.workDirectory(), metrics.runId(), options.audio(), cancellation, metrics);
            ImportLibrary library = new ImportLibrary(
                    host.root(), LOCKS.computeIfAbsent(host.root().id(), id -> new Object()), metrics);
            return new RunWiring(store, importers(downloaders), downloaders, library, downloaders);
        } catch (Exception | Error failure) {
            store.close();
            throw failure;
        }
    }

    /**
     * Refreshes the name, Tracks and completeness of every stored playlist from its provider without
     * downloading Audio or writing playlist files. The CSV Store writes each changed playlist straight to its
     * files. Provider failures are counted in the report, while cancellation and Store failures abort the run
     * (invalid CSV fails with DRIVE_STORE_INVALID).
     *
     * @param libraryLock taken only while the playlist files are read or written, so callers must not hold it
     * @param since when the refresh was asked for, in epoch milliseconds; playlists updated since are not read again
     * @param progress hears the name of a playlist being read and how many are done
     */
    public RemoteStoreRefresh.Report refreshRemote(Lock libraryLock, long since, ICancellation cancellation,
            RemoteStoreRefresh.IProgress progress, ImportMetrics metrics) throws Exception {
        try (YouTubeAudioDownloaderFactory downloaders = new YouTubeAudioDownloaderFactory(
                host.workDirectory(), metrics.runId(), options.audio(), cancellation, metrics)) {
            return new RemoteStoreRefresh(() -> openSaved(libraryLock, cancellation, metrics),
                    importers(downloaders), cancellation, progress,
                    options.parallelDownloads(), downloaders::cancel).run(since);
        } catch (InvalidStoreException invalid) {
            throw invalidStoreFailure();
        }
    }

    /**
     * Takes the library lock, waiting in short steps so cancellation ends the wait, and opens the files until closed.
     * Cancellation is checked again once the lock is held, because the user may have changed the library meanwhile.
     */
    private RemoteStoreRefresh.ISaved openSaved(Lock libraryLock, ICancellation cancellation, ImportMetrics metrics)
            throws Exception {
        do cancellation.check(); while (!libraryLock.tryLock(250, TimeUnit.MILLISECONDS));
        try {
            cancellation.check();
            TrackBlacklist blacklist = new TrackBlacklist(host.root().csvFiles().read(TrackBlacklist.FILE));
            IPlaylistStore store = metrics.measure("store_open", () -> new CsvPlaylistStore(host.root().csvFiles()));
            return new RemoteStoreRefresh.ISaved() {
                @Override public IPlaylistStore store() { return store; }
                @Override public TrackBlacklist blacklist() { return blacklist; }
                @Override public void close() throws IOException {
                    try { store.close(); } finally { libraryLock.unlock(); }
                }
            };
        } catch (Exception | Error failure) {
            libraryLock.unlock();
            throw failure;
        }
    }

    /**
     * Builds a registry that only recognizes and normalizes playlist and audio links in shared text; it holds no browser
     * or downloader, so asking it to read one fails. For UI validation before anything is queued.
     */
    public static PlaylistImporterRegistry linkRegistry() {
        IPlaylistImporter unavailable = (playlist, cancellation) -> {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "This registry only parses links.");
        };
        return new PlaylistImporterRegistry(List.of(
                new AmazonPlaylistImporter(Host.NO_BROWSER),
                new AppleMusicPlaylistImporter(new HttpPlaylistPageReader(AppleMusicLinks::redirect)),
                new SpotifyPlaylistImporter(new HttpPlaylistPageReader(SpotifyLinks::redirect)),
                new YouTubePlaylistImporter(unavailable)));
    }

    /** The DRIVE_STORE_INVALID failure that tells the user the Store's CSV files must be repaired before importing. */
    static ImportFailure invalidStoreFailure() {
        return new ImportFailure(ImportFailure.Code.DRIVE_STORE_INVALID, -1,
                "The portable playlist files are not valid.");
    }


    /** Build the provider registry (Amazon via browser, Apple Music and Spotify via HTTP page readers, YouTube via the downloader's playlist reader) used to pick an importer for the link. */
    private PlaylistImporterRegistry importers(YouTubeAudioDownloaderFactory downloaders) {
        return new PlaylistImporterRegistry(List.of(
                new AmazonPlaylistImporter(host.browsers()),
                new AppleMusicPlaylistImporter(new HttpPlaylistPageReader(AppleMusicLinks::redirect)),
                new SpotifyPlaylistImporter(new HttpPlaylistPageReader(SpotifyLinks::redirect)),
                new YouTubePlaylistImporter(downloaders::readPlaylist, downloaders::readAudio)));
    }
}
