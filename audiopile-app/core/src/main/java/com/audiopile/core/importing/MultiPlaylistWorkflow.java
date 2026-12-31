package com.audiopile.core.importing;

import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IImportStaging;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Runs the import of several playlist links as one job. A pool of {@code parallelism} workers each takes one
 * playlist at a time and processes it completely before taking the next: it reads the playlist from its provider
 * (PARSE) and stages the result, saves the playlist and its new Tracks in the Store (STORE), downloads the Audio
 * of its Tracks one after another (DOWNLOAD) and writes the playlist document (PUBLISH). The waiting of slow
 * providers and the downloads of different playlists therefore overlap. A Track that occurs in several playlists
 * is fetched once: the other workers wait for it and reuse the saved Audio. It reuses the single-playlist actions
 * ({@code ImportPlaylistAction}, {@code DownloadAudioAction}, {@code PublishPlaylistsAction}) and owns only the
 * multi-playlist orchestration. Playlists that were stored but not published when the job failed or was
 * cancelled are published at the end, so Audio that was already downloaded is published. A link that cannot be
 * parsed or stored is recorded and skipped without stopping the others. The staging and its job id are owned by
 * the caller (the job), which also deletes the staged rows afterwards.
 */
public final class MultiPlaylistWorkflow {
    /**
     * The outcome of one distinct link.
     *
     * @param failureCode safe failure code when the playlist could not be parsed or stored, otherwise empty
     * @param parseMillis time spent reading it from the provider
     * @param tracks Track occurrences of the playlist in the Store after storing (0 when it failed)
     * @param tracksFailed whether at least one of its Tracks failed to download
     * @param newlyPublished Tracks newly written to its published playlist document
     */
    public record PlaylistOutcome(String url, String name, String failureCode, long parseMillis, int tracks,
            boolean tracksFailed, int newlyPublished) {
        /** Whether the playlist itself could not be imported. */
        public boolean failed() { return !failureCode.isEmpty(); }
    }

    /**
     * What the workflow achieved so far.
     *
     * @param tracksTotal distinct Track identities that were downloaded or reused
     * @param occurrences Track occurrences across all playlists that were processed
     * @param parseMillisTotal sum of the per-playlist parse times
     * @param downloadMillis sum of the per-playlist download times, which overlap in wall time
     */
    public record Result(List<PlaylistOutcome> playlists, int tracksTotal, int occurrences, int downloaded,
            int reused, int failed, long parseMillisTotal, long downloadMillis) {
        public Result { playlists = List.copyOf(playlists); }
    }

    private final IPlaylistStore store;
    private final IPlaylistImporter importer;
    private final IAudioDownloaderFactory downloaders;
    private final int parallelism;
    private final IImportLibrary library;
    private final DownloadRetryHandler retry;
    private final ICancellation cancellation;
    private final ImportMetrics metrics;
    private final IImportStaging staging;
    private final String jobId;
    private final ImportRun run;

    // State of this one execution. The maps and counters are written by the workers; `rows` only by the thread that runs the job.
    private List<IImportStaging.PlaylistRow> rows = List.of();
    private final Map<Integer, String> storeFailures = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> storedTrackCounts = new ConcurrentHashMap<>();
    private final Map<Integer, String> storedUrls = new ConcurrentHashMap<>();
    private final Map<String, Integer> published = new ConcurrentHashMap<>();
    private final Set<String> identities = ConcurrentHashMap.newKeySet();
    private final AtomicInteger expectedOccurrences = new AtomicInteger();
    private final AtomicLong downloadMillis = new AtomicLong();
    private final Object storeLock = new Object();
    private final Object publishLock = new Object();
    private final ImportPlaylistAction importing;
    private final DownloadAudioAction downloading;
    private final PublishPlaylistsAction publishing;

    /**
     * @param staging holds the parsed playlists of {@code jobId}; the workflow writes and reads rows but never deletes them
     * @param parallelism requested number of playlists processed at once, clamped by {@code DownloadBatches.limit}
     */
    public MultiPlaylistWorkflow(IPlaylistStore store, IPlaylistImporter importer, IAudioDownloaderFactory downloaders,
            int parallelism, IImportLibrary library, DownloadRetryHandler retry, ICancellation cancellation,
            IProgressListener listener, ImportMetrics metrics, IImportStaging staging, String jobId) {
        this.store = store;
        this.importer = importer;
        this.downloaders = downloaders;
        this.parallelism = DownloadBatches.limit(parallelism);
        this.library = library;
        this.retry = retry;
        this.cancellation = cancellation;
        this.metrics = metrics;
        this.staging = staging;
        this.jobId = jobId;
        this.run = new ImportRun(metrics, cancellation, listener, null);
        this.run.jobTotal = expectedOccurrences::get;
        this.importing = new ImportPlaylistAction(store, importer, library, run);
        this.downloading = new DownloadAudioAction(store, downloaders, 1, library, retry, run);
        this.publishing = new PublishPlaylistsAction(store, library, run);
    }

    /**
     * Processes every distinct link, then publishes the stored playlists that no worker published. The first
     * failure while processing (cancellation included) is the primary failure and is rethrown after publishing,
     * with any publication failure added as suppressed; when processing succeeded, a publication failure is
     * rethrown itself. Use {@link #snapshot()} to read the counters after a failure.
     */
    public Result run(List<String> urls) throws Exception {
        cancellation.check();
        Throwable failure = null;
        try {
            metrics.measure("process_playlists", () -> {
                processPlaylists(urls);
                return null;
            });
            cancellation.check();
            run.downloadsCompleted = true;
        } catch (Exception | Error exception) {
            failure = exception;
        }
        failure = publishRemaining(failure);
        if (failure instanceof Exception exception) throw exception;
        if (failure instanceof Error error) throw error;
        return snapshot();
    }

    /** Builds the result from the counters of the work done so far; valid at any time, including after a failure. */
    public Result snapshot() {
        List<PlaylistOutcome> outcomes = new ArrayList<>();
        long parseTotal = 0;
        for (IImportStaging.PlaylistRow row : rows) {
            parseTotal += row.parseMillis();
            String failureCode = row.failed() ? row.failureCode() : storeFailures.getOrDefault(row.ordinal(), "");
            outcomes.add(new PlaylistOutcome(row.url(), row.name(), failureCode, row.parseMillis(),
                    storedTrackCounts.getOrDefault(row.ordinal(), 0), run.failedPlaylists.contains(row.url()),
                    published.getOrDefault(row.url(), 0)));
        }
        return new Result(outcomes, identities.size(), run.completed.get(), run.downloaded.get(), run.reused.get(),
                run.failed.get(), parseTotal, downloadMillis.get());
    }

    /** One distinct link to process: its place among the staged rows and the canonical link to read. */
    private record Item(int ordinal, PlaylistLink link) {}

    /**
     * Stages the links that cannot be canonicalized as failures, ignores links that canonicalize to an already
     * seen URL, and hands the others to up to {@code parallelism} workers, each processing one whole playlist at
     * a time. Cancellation and unexpected failures end the running downloads and the pool; the staged rows
     * are loaded afterwards, also after a failure, so {@link #snapshot()} can describe what was done.
     */
    private void processPlaylists(List<String> urls) throws Exception {
        try {
            List<Item> items = distinctItems(urls);
            DownloadBatches.run(items, parallelism, this::processPlaylist, cancellation, downloaders::cancel);
        } catch (Exception | Error failure) {
            try {
                rows = staging.playlists(jobId);
            } catch (IOException | RuntimeException unreadable) {
                failure.addSuppressed(unreadable);
            }
            throw failure;
        }
        rows = staging.playlists(jobId);
    }

    /**
     * Canonicalizes the links in order and numbers every distinct one; a link that cannot be canonicalized is
     * staged as a failure at once with its safe failure code, and a link that canonicalizes to an already seen URL
     * is ignored. Returns the links that are left to read.
     */
    private List<Item> distinctItems(List<String> urls) throws Exception {
        Set<String> seen = new HashSet<>();
        List<Item> items = new ArrayList<>();
        int ordinal = 0;
        for (String raw : urls) {
            cancellation.check();
            long start = System.nanoTime();
            String url = raw.strip();
            PlaylistLink link = null;
            String failureCode = "";
            try {
                link = importer.canonical(new PlaylistLink(url));
                url = link.url();
            } catch (RuntimeException invalid) {
                failureCode = ImportFailure.classify(invalid).code().value();
            }
            if (!seen.add(url)) continue;
            if (link != null) items.add(new Item(ordinal, link));
            else staging.putFailure(jobId, ordinal, url, (System.nanoTime() - start) / 1_000_000, failureCode);
            ordinal++;
        }
        run.playlistsTotal = ordinal;
        run.playlistsFinished.addAndGet(ordinal - items.size());
        return items;
    }

    /**
     * Processes one playlist completely: reads it, stores it, downloads its Tracks and publishes it, then counts
     * it as finished. A playlist that cannot be read or stored is recorded as failed and counts as finished too,
     * without stopping the other workers; a cancellation or an unexpected failure leaves it uncounted.
     */
    private void processPlaylist(Item item) throws Exception {
        cancellation.check();
        processOne(item);
        run.playlistFinished();
    }

    /** The steps of one playlist; each returns early when the playlist failed, which only ends this playlist. */
    private void processOne(Item item) throws Exception {
        ProviderPlaylist playlist = read(item);
        if (playlist == null) return;
        ImportStages.Prepared prepared = store(item, playlist);
        if (prepared == null) return;
        download(prepared, item.link().url());
        synchronized (publishLock) {
            publishOrRecordFailure(item.ordinal(), item.link().url());
        }
    }

    /**
     * Publishes one stored playlist. A failure of this playlist's publication (for example a previously published
     * document that no longer exists) is recorded as that playlist's failure and does not stop the job; only
     * cancellation ends it. The caller holds {@code publishLock}.
     */
    private void publishOrRecordFailure(int ordinal, String url) throws Exception {
        try {
            published.put(url, publishOne(url));
        } catch (InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            published.put(url, 0);
            storeFailures.put(ordinal, ImportFailure.classify(failure).code().value());
        }
    }

    /**
     * PARSE: reads one playlist from its provider and stages the result under the staging lock, because the
     * workers share the staging. The parse time covers the provider read only, not the wait for a free worker.
     * Only cancellation ends the job; any other read failure is staged as that playlist's failure and yields
     * {@code null}.
     */
    private ProviderPlaylist read(Item item) throws Exception {
        long start = System.nanoTime();
        run.reading(item.link().url());
        ProviderPlaylist playlist = null;
        String failureCode = "";
        try {
            playlist = metrics.measure("playlist_extract", () -> importer.importPlaylist(item.link(), cancellation));
        } catch (InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            failureCode = ImportFailure.classify(failure).code().value();
        }
        long millis = (System.nanoTime() - start) / 1_000_000;
        synchronized (staging) {
            if (playlist != null) staging.putPlaylist(jobId, item.ordinal(), playlist, millis);
            else staging.putFailure(jobId, item.ordinal(), item.link().url(), millis, failureCode);
        }
        return playlist;
    }

    /**
     * STORE: saves the parsed playlist through the single-playlist import action (which validates it, appends
     * its new Tracks and drops blacklisted ones), one playlist at a time because the name-clash check reads the
     * other playlists. An {@link ImportFailure} such as a playlist-name clash fails only this playlist and yields
     * {@code null}; any other failure aborts the job.
     */
    private ImportStages.Prepared store(Item item, ProviderPlaylist playlist) throws Exception {
        cancellation.check();
        try {
            ImportStages.Prepared prepared;
            synchronized (storeLock) {
                prepared = metrics.measure("import_playlist", () -> importing.execute(playlist));
            }
            storedTrackCounts.put(item.ordinal(), prepared.tracks().size());
            storedUrls.put(item.ordinal(), item.link().url());
            expectedOccurrences.addAndGet(prepared.tracks().size());
            return prepared;
        } catch (ImportFailure failure) {
            storeFailures.put(item.ordinal(), failure.code().value());
            return null;
        }
    }

    /**
     * DOWNLOAD: downloads the Tracks of one playlist one after another through {@code DownloadAudioAction}, which
     * waits for a Track that another worker is fetching and reuses it. Marks the playlist's downloads as ended
     * only when they all finished, so a cut-short playlist is not stamped as synced.
     */
    private void download(ImportStages.Prepared prepared, String url) throws Exception {
        for (StoredTrack track : prepared.tracks()) identities.add(track.track().identity());
        DownloadAudioAction.Scope scope = new DownloadAudioAction.Scope(prepared.playlist().name(),
                expectedOccurrences::get);
        long start = System.nanoTime();
        try {
            metrics.measure("download_audio", () -> {
                downloading.download(prepared.tracks(), scope);
                return null;
            });
        } finally {
            downloadMillis.addAndGet((System.nanoTime() - start) / 1_000_000);
        }
        run.finishDownloads(url);
    }

    /**
     * PUBLISH: publishes one stored playlist through {@code PublishPlaylistsAction} using the Tracks this run
     * committed for it, and returns how many Tracks it newly wrote. The caller holds the publication lock because
     * the action reconciles the library's audio index, which the workers must not do at the same time.
     */
    private int publishOne(String url) throws Exception {
        StoredPlaylist playlist = store.playlist(url);
        Map<String, StoredTrack> committed = new HashMap<>();
        run.committedTracks.forEach((key, track) -> {
            if (track.playlistUrl().equals(url)) committed.put(key, track);
        });
        return metrics.measure("publish_playlists", () -> publishing.execute(
                new ImportStages.PublicationRequest(Optional.ofNullable(playlist), committed))).newlyPublished();
    }

    /**
     * Publishes every stored playlist that no worker published, regardless of how the processing ended, so Audio
     * that was downloaded before a failure or cancellation is published. A failure of one playlist's publication
     * is recorded as that playlist's failure; any other failure does not stop the remaining playlists, and the
     * primary failure (or else the first of these failures) is returned with the others added as suppressed.
     */
    private Throwable publishRemaining(Throwable primary) {
        Throwable failure = primary;
        synchronized (publishLock) {
            for (Map.Entry<Integer, String> stored : new ArrayList<>(storedUrls.entrySet())) {
                if (published.containsKey(stored.getValue())) continue;
                try {
                    publishOrRecordFailure(stored.getKey(), stored.getValue());
                } catch (Exception | Error exception) {
                    if (failure == null) failure = exception;
                    else failure.addSuppressed(exception);
                }
            }
        }
        return failure;
    }
}
