package com.audiopile.core.importing;

import com.audiopile.core.interfaces.Cancellation;

import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.PlaylistStore;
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
            long wallMillis, ImportStages.Published publication) {}
    public interface ProgressListener { void update(Progress progress); }
    public interface Downloader extends AutoCloseable {
        String search(ProviderTrack track, int variant, Set<String> excluded) throws Exception;
        File download(ProviderTrack track, String url, boolean fresh) throws Exception;
        boolean quarantineInvalidSource() throws Exception;
        default boolean coverArtEnabled() { return false; }
        default byte[] coverArt(ProviderTrack track) throws Exception { return null; }
        @Override default void close() throws Exception {}
    }
    public interface DownloaderFactory {
        Downloader open(ProviderTrack track, IntConsumer percent) throws Exception;
        default void cancel() {}
        default boolean ownsChildren() { return true; }
    }
    public interface Library {
        default boolean blacklisted(ProviderTrack track) throws IOException { return false; }
        ExistingAudio existing(ProviderTrack track) throws IOException;
        String save(File file, ProviderTrack track, String youtubeUrl) throws IOException;
        String publish(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException;
        default String existingPlaylist(StoredPlaylist playlist) throws IOException {
            return playlist.documentUri();
        }
        void exportMetadata(PlaylistStore store) throws IOException;
        default void enrichCoverArt(ExistingAudio audio, ProviderTrack track, Downloader downloader,
                Cancellation stop) throws Exception {}
    }

    private final PlaylistStore store;
    private final PlaylistImporter importer;
    private final DownloaderFactory downloaders;
    private final int parallelism;
    private final Library library;
    private final DownloadRetryHandler retry;
    private final Cancellation cancellation;
    private final ProgressListener listener;
    private final ImportMetrics metrics;

    public ImportWorkflow(PlaylistStore store, PlaylistImporter importer, Downloader downloader, Library library,
            DownloadRetryHandler retry, Cancellation cancellation,
            ProgressListener listener, ImportMetrics metrics) {
        this(store, importer, new DownloaderFactory() {
            @Override public Downloader open(ProviderTrack track, IntConsumer percent) { return downloader; }
            @Override public boolean ownsChildren() { return false; }
        }, 1, library, retry, cancellation, listener, metrics);
    }

    public ImportWorkflow(PlaylistStore store, PlaylistImporter importer, DownloaderFactory downloaders,
            int parallelism, Library library, DownloadRetryHandler retry, Cancellation cancellation,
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
    public Report run(ImportStages.Request request) throws Exception {
        cancellation.check();
        ImportStages.Request normalized = new ImportStages.Request(
                importer.canonical(request.playlist()), request.retryOnly());
        ImportRun run = new ImportRun(metrics, cancellation, listener, store.playlist(normalized.playlist().url()));
        ImportAction<ImportStages.Request, ImportStages.Prepared> importing = run.measured(
                "import_playlist", new ImportPlaylistAction(store, importer, library, run));
        ImportAction<ImportStages.Prepared, ImportStages.Downloaded> downloading = run.measured(
                "download_audio", new DownloadAudioAction(store, downloaders, parallelism, library, retry, run));
        ImportAction<ImportStages.PublicationRequest, ImportStages.Published> publishing = run.measured(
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
