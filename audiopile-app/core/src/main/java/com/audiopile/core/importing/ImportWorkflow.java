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
/** Composes one typed provider-independent action chain with mandatory recovery publication. */
public final class ImportWorkflow {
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

    /** Execute typed import/download actions, then publish even after cancellation or partial failure.
     * Preserve the original failure if finalization also fails, retaining the latter as suppressed.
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

    public Report run(String url, boolean retryOnly) throws Exception {
        return run(new ImportStages.Request(new PlaylistLink(url), retryOnly));
    }
}
