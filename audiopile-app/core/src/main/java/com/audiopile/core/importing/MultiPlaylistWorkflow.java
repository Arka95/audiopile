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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Runs the import of several playlist links as one job in four stages: PARSE reads every link and stages the
 * result, STORE saves each staged playlist and its new Tracks in the Store, DOWNLOAD fetches the Audio of the
 * distinct Tracks across all playlists once each, and PUBLISH writes every stored playlist. It reuses the
 * single-playlist actions ({@code ImportPlaylistAction}, {@code DownloadAudioAction},
 * {@code PublishPlaylistsAction}) and owns only the multi-playlist orchestration. PUBLISH always runs, even
 * after a failure or cancellation, so Audio that was already downloaded is published. A link that cannot be
 * parsed or stored is recorded and skipped without stopping the others. The staging and its job id are owned by
 * the caller (the job), which also deletes the staged rows afterwards.
 */
public final class MultiPlaylistWorkflow {
    /** Number of distinct Track identities fetched from the staging and downloaded per round. */
    static final int PAGE_SIZE = 500;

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
     * @param downloadMillis wall time of the download stage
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

    // State of this one execution; written only by the thread that runs the stages.
    private List<IImportStaging.PlaylistRow> rows = List.of();
    private final Map<Integer, String> storeFailures = new HashMap<>();
    private final Map<Integer, Integer> storedTrackCounts = new HashMap<>();
    private final Map<String, Integer> published = new HashMap<>();
    private int tracksTotal;
    private long downloadMillis;

    /**
     * @param staging holds the parsed playlists of {@code jobId}; the workflow writes and reads rows but never deletes them
     * @param parallelism requested download parallelism, clamped by {@code DownloadBatches.limit}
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
    }

    /**
     * Runs PARSE, STORE and DOWNLOAD in order, then PUBLISH whatever happened. The first failure of the first
     * three stages (cancellation included) is the primary failure and is rethrown after publishing, with any
     * publication failure added as suppressed; when the stages succeeded, a publication failure is rethrown
     * itself. Use {@link #snapshot()} to read the counters after a failure.
     */
    public Result run(List<String> urls) throws Exception {
        cancellation.check();
        Throwable failure = null;
        try {
            metrics.measure("parse_playlists", () -> {
                parse(urls);
                return null;
            });
            store();
            download();
            cancellation.check();
            run.downloadsCompleted = true;
        } catch (Exception | Error exception) {
            failure = exception;
        }
        failure = publish(failure);
        if (failure instanceof Exception exception) throw exception;
        if (failure instanceof Error error) throw error;
        return snapshot();
    }

    /** Builds the result from the counters of the stages run so far; valid at any time, including after a failure. */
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
        return new Result(outcomes, tracksTotal, run.completed.get(), run.downloaded.get(), run.reused.get(),
                run.failed.get(), parseTotal, downloadMillis);
    }

    /**
     * PARSE: reads each distinct link in order and stages the playlist with its parse time. A link that cannot
     * be canonicalized or read is staged as a failure with its safe failure code and skipped; cancellation and
     * staging errors abort the stage. Links that canonicalize to an already seen URL are ignored.
     */
    private void parse(List<String> urls) throws Exception {
        Set<String> seen = new HashSet<>();
        int ordinal = 0;
        for (String raw : urls) {
            cancellation.check();
            long start = System.nanoTime();
            String url = raw.strip();
            String failureCode = "";
            PlaylistLink link = null;
            try {
                link = importer.canonical(new PlaylistLink(url));
                url = link.url();
            } catch (RuntimeException invalid) {
                failureCode = ImportFailure.classify(invalid).code().value();
            }
            if (!seen.add(url)) continue;
            ProviderPlaylist playlist = null;
            if (link != null) {
                PlaylistLink source = link;
                run.progress("reading_playlist", "", urls.size(), url, 0);
                try {
                    playlist = metrics.measure("playlist_extract", () -> importer.importPlaylist(source, cancellation));
                } catch (InterruptedException cancelled) {
                    throw cancelled;
                } catch (Exception failure) {
                    failureCode = ImportFailure.classify(failure).code().value();
                }
            }
            long millis = (System.nanoTime() - start) / 1_000_000;
            if (playlist != null) staging.putPlaylist(jobId, ordinal, playlist, millis);
            else staging.putFailure(jobId, ordinal, url, millis, failureCode);
            ordinal++;
        }
        rows = staging.playlists(jobId);
    }

    /**
     * STORE: saves every successfully parsed playlist through the single-playlist import action (which validates
     * it, appends its new Tracks and drops blacklisted ones). An {@link ImportFailure} such as a playlist-name
     * clash fails only that playlist; any other failure aborts the job.
     */
    private void store() throws Exception {
        ImportPlaylistAction action = new ImportPlaylistAction(store, importer, library, run);
        for (IImportStaging.PlaylistRow row : rows) {
            if (row.failed()) continue;
            cancellation.check();
            ProviderPlaylist playlist = staging.playlist(jobId, row.ordinal());
            try {
                ImportStages.Prepared prepared = metrics.measure("import_playlist", () -> action.execute(playlist));
                storedTrackCounts.put(row.ordinal(), prepared.tracks().size());
            } catch (ImportFailure failure) {
                storeFailures.put(row.ordinal(), failure.code().value());
            }
        }
    }

    /**
     * DOWNLOAD: pages through the distinct Track identities in the staging; for each page it loads the stored
     * occurrences of those identities from every stored playlist that contains them and hands the groups to
     * {@code DownloadAudioAction}, which downloads each identity once and checkpoints every occurrence. Store
     * rows of Tracks the provider no longer lists are not part of the staged identities and are left untouched.
     */
    private void download() throws Exception {
        Set<String> storedUrls = new HashSet<>();
        int expected = 0;
        for (IImportStaging.PlaylistRow row : rows) {
            if (storedTrackCounts.containsKey(row.ordinal())) storedUrls.add(row.url());
            expected += storedTrackCounts.getOrDefault(row.ordinal(), 0);
        }
        DownloadAudioAction action = new DownloadAudioAction(store, downloaders, parallelism, library, retry, run);
        DownloadAudioAction.Scope scope = new DownloadAudioAction.Scope("", expected);
        long start = System.nanoTime();
        try {
            metrics.measure("download_audio", () -> {
                String after = "";
                while (true) {
                    cancellation.check();
                    List<IImportStaging.StagedIdentity> page = staging.identities(jobId, after, PAGE_SIZE);
                    if (page.isEmpty()) return null;
                    after = page.get(page.size() - 1).identity();
                    List<List<StoredTrack>> groups = occurrences(page, storedUrls);
                    tracksTotal += groups.size();
                    action.downloadGroups(groups, scope);
                }
            });
        } finally {
            downloadMillis = (System.nanoTime() - start) / 1_000_000;
        }
    }

    /**
     * Returns, for each identity of the page that has stored occurrences, the group of all its occurrences across
     * the stored playlists, in page order. Identities whose occurrences were all removed (blacklisted) are omitted.
     */
    private List<List<StoredTrack>> occurrences(List<IImportStaging.StagedIdentity> page, Set<String> storedUrls)
            throws Exception {
        Map<String, List<StoredTrack>> groups = new LinkedHashMap<>();
        Set<String> urls = new LinkedHashSet<>();
        for (IImportStaging.StagedIdentity identity : page) {
            groups.put(identity.identity(), new ArrayList<>());
            for (String url : identity.playlistUrls()) if (storedUrls.contains(url)) urls.add(url);
        }
        for (String url : urls) {
            for (StoredTrack track : store.tracks(url)) {
                List<StoredTrack> group = groups.get(track.track().identity());
                if (group != null) group.add(track);
            }
        }
        return groups.values().stream().filter(group -> !group.isEmpty()).toList();
    }

    /**
     * PUBLISH: publishes every stored playlist through {@code PublishPlaylistsAction} using the Tracks this run
     * committed for it, regardless of how the earlier stages ended. A failure does not stop the remaining
     * playlists; the primary failure (or else the first publication failure) is returned with the others added
     * as suppressed.
     */
    private Throwable publish(Throwable primary) {
        Throwable failure = primary;
        PublishPlaylistsAction action = new PublishPlaylistsAction(store, library, run);
        for (IImportStaging.PlaylistRow row : rows) {
            if (!storedTrackCounts.containsKey(row.ordinal())) continue;
            try {
                StoredPlaylist playlist = store.playlist(row.url());
                Map<String, StoredTrack> committed = new HashMap<>();
                run.committedTracks.forEach((key, track) -> {
                    if (track.playlistUrl().equals(row.url())) committed.put(key, track);
                });
                ImportStages.Published result = metrics.measure("publish_playlists", () -> action.execute(
                        new ImportStages.PublicationRequest(Optional.ofNullable(playlist), committed)));
                published.put(row.url(), result.newlyPublished());
            } catch (Exception | Error exception) {
                if (failure == null) failure = exception;
                else failure.addSuppressed(exception);
            }
        }
        return failure;
    }
}
