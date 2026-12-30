package com.audiopile.core;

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
import com.audiopile.core.interfaces.IStateStore;
import com.audiopile.core.interfaces.IStoreDatabases;
import com.audiopile.core.library.ImportLibrary;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.store.DriveStoreRefresh;
import com.audiopile.core.store.PlaylistStores;
import com.audiopile.core.store.StoreHost;
import com.audiopile.core.store.TrackBlacklist;
import java.io.File;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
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
    public record Host(ILibraryRoot root, IStoreDatabases databases, IStateStore state,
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

    /** Per-run choices: Store backend, Audio settings (format, bitrate, CoverArt), download parallelism, and whether to retry only previously failed Tracks. */
    public record Options(PlaylistStores.Backend backend, AudioSettings audio, int parallelDownloads,
                          boolean retryOnly) {}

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
        } catch (PlaylistStores.PortableStoreConflictException conflict) {
            throw driveStoreFailure(conflict);
        }
    }

    /**
     * Opens everything a run needs, in order: reconciles the drive Store (SQLite backend), opens the Store, then
     * creates the downloader factory, the library and the provider registry. If a later step fails, the Store is
     * closed again. The caller closes the result; it may throw {@code PortableStoreConflictException}.
     */
    RunWiring open(ICancellation cancellation, ImportMetrics metrics) throws Exception {
        StoreHost storeHost = new StoreHost(host.root(), host.databases(), host.state());
        refreshDriveStore(storeHost, metrics);
        IPlaylistStore store = metrics.measure("store_open", () -> PlaylistStores.open(storeHost, options.backend()));
        try {
            YouTubeAudioDownloaderFactory downloaders = new YouTubeAudioDownloaderFactory(
                    host.workDirectory(), metrics.runId(), options.audio(), cancellation, metrics);
            ImportLibrary library = new ImportLibrary(
                    host.root(), host.state(), LOCKS.computeIfAbsent(host.root().id(), id -> new Object()), metrics);
            return new RunWiring(store, importers(downloaders), downloaders, library, downloaders);
        } catch (Exception | Error failure) {
            store.close();
            throw failure;
        }
    }

    /**
     * Refreshes the name, Tracks and completeness of every stored playlist from its provider without
     * downloading Audio or writing playlist files. For the SQLite backend the drive store is reconciled first
     * (an invalid one fails with DRIVE_STORE_INVALID) and the portable CSV pair is exported after each changed
     * playlist; the CSV backend edits its files directly. Provider failures are counted in the report, while
     * cancellation, Store and export failures abort the run. Callers hold the library configuration lock.
     */
    public RemoteStoreRefresh.Report refreshRemote(ICancellation cancellation, ImportMetrics metrics)
            throws Exception {
        StoreHost storeHost = new StoreHost(host.root(), host.databases(), host.state());
        try {
            refreshDriveStore(storeHost, metrics);
            TrackBlacklist blacklist = new TrackBlacklist(host.root().csvFiles().read(TrackBlacklist.FILE));
            try (IPlaylistStore store = metrics.measure("store_open",
                         () -> PlaylistStores.open(storeHost, options.backend()));
                 YouTubeAudioDownloaderFactory downloaders = new YouTubeAudioDownloaderFactory(
                         host.workDirectory(), metrics.runId(), options.audio(), cancellation, metrics)) {
                RemoteStoreRefresh.IExport export = snapshot -> {
                    if (options.backend() == PlaylistStores.Backend.SQLITE) {
                        PlaylistStores.exportPortable(snapshot, host.root(), host.state());
                    }
                };
                return new RemoteStoreRefresh(store, importers(downloaders), blacklist, cancellation, export).run();
            }
        } catch (PlaylistStores.PortableStoreConflictException conflict) {
            throw driveStoreFailure(conflict);
        }
    }

    /**
     * Builds a registry that only recognizes and normalizes playlist links in shared text; it holds no browser or
     * downloader, so asking it to read a playlist fails. For UI validation before anything is queued.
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

    /** Maps a refused portable export to the DRIVE_STORE_* failure code that tells the user which side to fix. */
    static ImportFailure driveStoreFailure(PlaylistStores.PortableStoreConflictException conflict) {
        return new ImportFailure(switch (conflict.conflict()) {
            case INVALID_CSV -> ImportFailure.Code.DRIVE_STORE_INVALID;
            case EXTERNAL_CHANGE -> ImportFailure.Code.DRIVE_STORE_CHANGED;
            case DIVERGED -> ImportFailure.Code.DRIVE_STORE_CONFLICT;
        }, -1, "The portable playlist store conflicts with the device store.");
    }

    /**
     * For the SQLite backend, reconcile the device Store with the portable playlist files on the drive before importing,
     * failing the run when those files are invalid. Other backends skip this step.
     */
    private void refreshDriveStore(StoreHost storeHost, ImportMetrics metrics) throws Exception {
        if (options.backend() != PlaylistStores.Backend.SQLITE) return;
        DriveStoreRefresh.Outcome outcome = metrics.measure("store_reconcile",
                () -> DriveStoreRefresh.refresh(storeHost, options.backend()));
        if (outcome == DriveStoreRefresh.Outcome.INVALID_DRIVE_STORE) {
            throw new ImportFailure(ImportFailure.Code.DRIVE_STORE_INVALID, -1,
                    "The portable playlist files are not valid.");
        }
    }

    /** Build the provider registry (Amazon via browser, Apple Music and Spotify via HTTP page readers, YouTube via the downloader's playlist reader) used to pick an importer for the link. */
    private PlaylistImporterRegistry importers(YouTubeAudioDownloaderFactory downloaders) {
        return new PlaylistImporterRegistry(List.of(
                new AmazonPlaylistImporter(host.browsers()),
                new AppleMusicPlaylistImporter(new HttpPlaylistPageReader(AppleMusicLinks::redirect)),
                new SpotifyPlaylistImporter(new HttpPlaylistPageReader(SpotifyLinks::redirect)),
                new YouTubePlaylistImporter(downloaders::readPlaylist)));
    }
}
