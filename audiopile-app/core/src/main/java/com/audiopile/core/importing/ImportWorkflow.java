package com.audiopile.core.importing;

import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.util.Set;
/**
 * Runs one playlist import end to end: import the playlist metadata, download the Audio for its
 * Tracks, then publish the playlist. The three steps are typed {@code IImportAction}s chained
 * together and timed by {@code ImportMetrics}. The publish step runs in a {@code finally} block, so
 * Audio that was downloaded before a failure or cancellation is still published; this class is
 * provider-independent and owns only the orchestration, not any step's work.
 */
public final class ImportWorkflow {
    /** Outcome of a finished run: playlist name, download counters, whether the provider count was verified, timing and publication. */
    public record Report(
            String playlistName, int total, int downloaded, int reused,
            int failed, boolean countVerified, int expectedCount,
            long wallMillis, ImportStages.Published publication) {}

    private final IPlaylistStore store;
    private final IPlaylistImporter importer;
    private final IAudioDownloaderFactory downloaders;
    private final int parallelism;
    private final IImportLibrary library;
    private final DownloadRetryHandler retry;
    private final ICancellation cancellation;
    private final IProgressListener listener;
    private final ImportMetrics metrics;

    /**
     * Convenience constructor for a single caller-owned downloader: it is wrapped so the workflow's
     * per-Track {@code close()} does not close it, and downloads run one at a time (parallelism 1).
     */
    public ImportWorkflow(IPlaylistStore store, IPlaylistImporter importer, IAudioDownloader downloader,
            IImportLibrary library, DownloadRetryHandler retry, ICancellation cancellation,
            IProgressListener listener, ImportMetrics metrics) {
        this(store, importer, (track, percent) -> new SharedDownloader(downloader),
                1, library, retry, cancellation, listener, metrics);
    }

    /** A view of a caller-owned downloader whose {@code close()} leaves the real downloader open. */
    private record SharedDownloader(IAudioDownloader delegate) implements IAudioDownloader {
        @Override public String search(ProviderTrack track, int variant, Set<String> excluded) throws Exception {
            return delegate.search(track, variant, excluded);
        }
        @Override public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
            return delegate.download(track, url, fresh);
        }
        @Override public boolean quarantineInvalidSource() throws Exception {
            return delegate.quarantineInvalidSource();
        }
        @Override public boolean coverArtEnabled() { return delegate.coverArtEnabled(); }
        @Override public byte[] coverArt(ProviderTrack track) throws Exception { return delegate.coverArt(track); }
        @Override public void close() {}
    }

    /**
     * Full constructor: the factory opens a downloader per Track, and the requested parallelism is
     * clamped to the allowed range by {@code DownloadBatches.limit}.
     */
    public ImportWorkflow(IPlaylistStore store, IPlaylistImporter importer, IAudioDownloaderFactory downloaders,
            int parallelism, IImportLibrary library, DownloadRetryHandler retry, ICancellation cancellation,
            IProgressListener listener, ImportMetrics metrics) {
        this.store = store;
        this.importer = importer;
        this.downloaders = downloaders;
        this.parallelism = DownloadBatches.limit(parallelism);
        this.library = library;
        this.retry = retry;
        this.cancellation = cancellation;
        this.listener = listener;
        this.metrics = metrics;
    }

    /**
     * Canonicalizes the link, then runs import then download as one chain. Whatever happens, the
     * publish step runs afterwards from the run's journal, so finished Audio is published even after
     * cancellation or partial failure. A publish failure is attached as suppressed to the original
     * failure, or thrown itself when the chain succeeded; a successful run returns the {@code Report}.
     */
    public Report run(ImportStages.Request request) throws Exception {
        cancellation.check();
        ImportStages.Request normalized = new ImportStages.Request(
                importer.canonical(request.playlist()), request.retryOnly());
        ImportRun run = new ImportRun(metrics, cancellation, listener, store.playlist(normalized.playlist().url()));
        IImportAction<ImportStages.Request, ImportStages.Prepared> importing = run.measured(
                "import_playlist", new ImportPlaylistAction(store, importer, library, run));
        IImportAction<ImportStages.Prepared, ImportStages.Downloaded> downloading = run.measured(
                "download_audio", new DownloadAudioAction(store, downloaders, parallelism, library, retry, run));
        IImportAction<ImportStages.PublicationRequest, ImportStages.Published> publishing = run.measured(
                "publish_playlists", new PublishPlaylistsAction(store, library, run));
        ImportStages.Downloaded downloaded;
        ImportStages.Published published;
        Throwable failure = null;
        try {
            downloaded = importing.andThen(downloading).execute(normalized);
            run.cancellation.check();
            run.downloadsCompleted = true;
        } catch (Exception | Error exception) {
            failure = exception;
            throw exception;
        } finally {
            try {
                published = publishing.execute(run.publication());
            } catch (Exception | Error exception) {
                if (failure == null) throw exception;
                failure.addSuppressed(exception);
                published = null;
            }
        }
        ImportStages.DownloadSummary summary = downloaded.summary();
        return new Report(downloaded.prepared().playlist().name(), summary.total(), summary.downloaded(),
                summary.reused(), summary.failed(), downloaded.prepared().playlist().countVerified(),
                downloaded.prepared().playlist().expectedCount(), metrics.wallMillis(), published);
    }

    /** Convenience overload that builds the request from a playlist URL string. */
    public Report run(String url, boolean retryOnly) throws Exception {
        return run(new ImportStages.Request(new PlaylistLink(url), retryOnly));
    }
}
