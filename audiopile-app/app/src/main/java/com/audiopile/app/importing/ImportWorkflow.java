package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;

/** Composes one typed provider-independent action chain with mandatory recovery publication. */
public final class ImportWorkflow {
    public record ExistingAudio(String youtubeUrl, String path) {}
    public record Progress(
            String stage, String playlistName, int total, int completed,
            int downloaded, int reused, int failed, String title, int attempt, int percent) {}
    public record Report(
            String playlistName, int total, int downloaded, int reused,
            int failed, boolean countVerified, int expectedCount,
            long wallMillis, ImportContracts.Published publication) {}
    public interface ProgressListener { void update(Progress progress); }
    public interface Downloader extends AutoCloseable {
        String search(RemoteTrack track, int variant, Set<String> excluded) throws Exception;
        File download(RemoteTrack track, String url, boolean fresh) throws Exception;
        boolean quarantineInvalidSource() throws Exception;
        default boolean artworkEnabled() { return false; }
        default byte[] artwork(RemoteTrack track) throws Exception { return null; }
        @Override default void close() throws Exception {}
    }
    public interface DownloaderFactory {
        Downloader open(RemoteTrack track, IntConsumer percent) throws Exception;
        default void cancel() {}
        default boolean ownsChildren() { return true; }
    }
    public interface Library {
        default boolean blacklisted(RemoteTrack track) throws IOException { return false; }
        ExistingAudio existing(RemoteTrack track) throws IOException;
        String save(File file, RemoteTrack track, String youtubeUrl) throws IOException;
        String publish(CatalogPlaylist playlist, List<CatalogSong> songs) throws IOException;
        default String existingPlaylist(CatalogPlaylist playlist) throws IOException {
            return playlist.documentUri();
        }
        void exportMetadata(CatalogStore store) throws IOException;
        default void enrichArtwork(ExistingAudio audio, RemoteTrack track, Downloader downloader,
                SongRetryHandler.Cancellation stop) throws Exception {}
    }

    private final CatalogStore store;
    private final PlaylistImport importer;
    private final DownloaderFactory downloaders;
    private final int parallelism;
    private final Library library;
    private final SongRetryHandler retry;
    private final SongRetryHandler.Cancellation cancellation;
    private final ProgressListener listener;
    private final ImportMetrics metrics;

    public ImportWorkflow(CatalogStore store, PlaylistImport importer, Downloader downloader, Library library,
            SongRetryHandler retry, SongRetryHandler.Cancellation cancellation,
            ProgressListener listener, ImportMetrics metrics) {
        this(store, importer, new DownloaderFactory() {
            @Override public Downloader open(RemoteTrack track, IntConsumer percent) { return downloader; }
            @Override public boolean ownsChildren() { return false; }
        }, 1, library, retry, cancellation, listener, metrics);
    }

    public ImportWorkflow(CatalogStore store, PlaylistImport importer, DownloaderFactory downloaders,
            int parallelism, Library library, SongRetryHandler retry, SongRetryHandler.Cancellation cancellation,
            ProgressListener listener, ImportMetrics metrics) {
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
    public Report run(ImportContracts.Request request) throws Exception {
        cancellation.check();
        ImportContracts.Request normalized = new ImportContracts.Request(
                importer.canonical(request.playlist()), request.retryOnly());
        ImportRun run = new ImportRun(metrics, cancellation, listener, store.playlist(normalized.playlist().url()));
        ImportAction<ImportContracts.Request, ImportContracts.Prepared> importing = run.measured(
                "import_playlist", new ImportPlaylistAction(store, importer, library, run));
        ImportAction<ImportContracts.Prepared, ImportContracts.Downloaded> downloading = run.measured(
                "download_songs", new DownloadSongsAction(store, downloaders, parallelism, library, retry, run));
        ImportAction<ImportContracts.PublicationRequest, ImportContracts.Published> publishing = run.measured(
                "publish_playlists", new PublishPlaylistsAction(store, library, run));
        ImportContracts.Downloaded downloaded;
        ImportContracts.Published published;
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
        ImportContracts.DownloadSummary summary = downloaded.summary();
        return new Report(downloaded.prepared().playlist().name(), summary.total(), summary.downloaded(),
                summary.reused(), summary.failed(), downloaded.prepared().playlist().countVerified(),
                downloaded.prepared().playlist().expectedCount(), metrics.wallMillis(), published);
    }

    public Report run(String url, boolean retryOnly) throws Exception {
        return run(new ImportContracts.Request(new Playlist(url), retryOnly));
    }
}
