package com.audiopile.core.importing;

import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredTrack;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
/**
 * Workflow step 2: downloads the audio for every Track in the {@code Prepared} stage and hands a
 * {@code Downloaded} stage (the same prepared data plus the run summary) to the publish step.
 * Occurrences of the same Track identity are grouped so each identity is downloaded once, groups run
 * in bounded parallel batches, and the outcomes (downloaded, reused or failed) that changed a row are saved to
 * the Store in one write per download call, also after a failure or cancellation. If that write is lost, audio
 * saved in the call is found again through the library's audio index on the next run.
 */
final class DownloadAudioAction implements IImportAction<ImportStages.Prepared, ImportStages.Downloaded> {
    private final IPlaylistStore store;
    private final IAudioDownloaderFactory downloaders;
    private final int parallelism;
    private final IImportLibrary library;
    private final DownloadRetryHandler retry;
    private final ImportRun run;
    private final Set<String> coverArtChecked = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, java.util.concurrent.locks.ReentrantLock> identityLocks =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, StoredTrack> failedOutcomes = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<String, StoredTrack> savedOutcomes = new java.util.concurrent.ConcurrentHashMap<>();

    DownloadAudioAction(IPlaylistStore store, IAudioDownloaderFactory downloaders, int parallelism,
            IImportLibrary library, DownloadRetryHandler retry, ImportRun run) {
        this.store = store;
        this.downloaders = downloaders;
        this.parallelism = parallelism;
        this.library = library;
        this.retry = retry;
        this.run = run;
    }

    /**
     * Groups the prepared occurrences by Track identity (keeping playlist order) and downloads the
     * groups through {@code DownloadBatches}, which cancels the native downloaders on failure.
     * Returns the prepared data with the final counters once every occurrence is accounted for.
     */
    @Override public ImportStages.Downloaded execute(ImportStages.Prepared prepared) throws Exception {
        download(prepared.tracks(), new Scope(prepared.playlist().name(), prepared.tracks().size()));
        return new ImportStages.Downloaded(prepared, run.summary(prepared.tracks().size()));
    }

    /**
     * Groups the occurrences by Track identity (keeping playlist order) and downloads the groups, which the
     * multi-playlist job calls once per playlist from several threads at the same time.
     */
    void download(List<StoredTrack> tracks, Scope scope) throws Exception {
        Map<String, List<StoredTrack>> identities = new LinkedHashMap<>();
        for (StoredTrack track : tracks) {
            identities.computeIfAbsent(track.track().identity(), ignored -> new ArrayList<>()).add(track);
        }
        downloadGroups(new ArrayList<>(identities.values()), scope);
    }

    /**
     * What progress updates report while groups download: a display name and the number of occurrences in the
     * whole run, which may still grow while the multi-playlist job reads more playlists.
     */
    record Scope(String name, java.util.function.IntSupplier totalSupplier) {
        Scope(String name, int total) { this(name, () -> total); }

        int total() { return totalSupplier.getAsInt(); }
    }

    /**
     * Downloads already grouped occurrences (one group per Track identity, which may span several
     * playlists) through {@code DownloadBatches}, so each identity is fetched once. Rows whose outcome changed
     * are saved to the Store in one write when the call ends. Counters in the run accumulate across calls,
     * which lets the multi-playlist job feed the identities page by page.
     */
    void downloadGroups(List<List<StoredTrack>> groups, Scope scope) throws Exception {
        Map<String, StoredTrack> changed = new java.util.concurrent.ConcurrentHashMap<>();
        Throwable failure = null;
        try {
            DownloadBatches.run(groups, parallelism, group -> processGroup(group, scope, changed),
                    run.cancellation, downloaders::cancel);
        } catch (Exception | Error error) {
            failure = error;
            throw error;
        } finally {
            flush(changed, failure);
        }
    }

    /**
     * Writes the rows whose outcome changed during this call to the Store in one write, also after a failure or
     * cancellation so finished Tracks are kept. Runs after every download task has stopped. The thread's interrupt
     * flag is cleared during the write and restored afterwards, because the Store write refuses to run while it is
     * set. A write failure is thrown, or added as suppressed to the failure already in flight.
     */
    private void flush(Map<String, StoredTrack> changed, Throwable failure) throws Exception {
        if (changed.isEmpty()) return;
        boolean interrupted = Thread.interrupted();
        try {
            run.metrics.measureIo("store_checkpoint", () -> {
                store.putTracks(new ArrayList<>(changed.values()));
                return null;
            });
        } catch (Exception | Error writeFailure) {
            if (failure == null) throw writeFailure;
            failure.addSuppressed(writeFailure);
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    /**
     * Processes the occurrences of one Track identity sequentially with a single downloader that is
     * closed afterwards. Each changed result is recorded in {@code changed}, which {@link #downloadGroups}
     * saves to the Store in one write, and later duplicates reuse earlier outcomes from this group, so audio is
     * fetched at most once. A lock per identity makes a worker that reaches a Track another worker is already
     * fetching wait for it, then reuse the saved audio (or its failure) instead of fetching it again.
     */
    private void processGroup(List<StoredTrack> group, Scope scope, Map<String, StoredTrack> changed)
            throws Exception {
        ProviderTrack track = group.get(0).track();
        java.util.concurrent.locks.ReentrantLock identityLock =
                identityLocks.computeIfAbsent(track.identity(), ignored -> new java.util.concurrent.locks.ReentrantLock());
        identityLock.lockInterruptibly();
        try {
            processLockedGroup(group, scope, track, changed);
        } finally {
            identityLock.unlock();
        }
    }

    /** The body of {@link #processGroup}, run while this thread holds the lock of the group's identity. */
    private void processLockedGroup(List<StoredTrack> group, Scope scope, ProviderTrack track,
            Map<String, StoredTrack> changed) throws Exception {
        Map<String, StoredTrack> outcomes = new HashMap<>();
        IAudioDownloader downloader = downloaders.open(track, percent -> {
            run.percentages.put(track.identity(), Math.max(0, Math.min(100, percent)));
            run.progress("downloading", scope.name(), scope.total(), track.title(),
                    run.attempts.getOrDefault(track.identity(), 0));
        });
        try (downloader) {
            for (StoredTrack original : group) {
                run.cancellation.check();
                progress(scope, original.track().title(), 0);
                StoredTrack result = process(original, outcomes, scope, downloader);
                if (!result.equals(original)) changed.put(result.key(), result);
                outcomes.put(result.track().identity(), result);
                if (StoredTrack.DOWNLOADED.equals(result.status())) savedOutcomes.put(result.track().identity(), result);
                if (StoredTrack.FAILED.equals(result.status())) {
                    failedOutcomes.put(result.track().identity(), result);
                    run.failed.incrementAndGet();
                    run.failedPlaylists.add(result.playlistUrl());
                }
                run.percentages.remove(track.identity());
                run.completed.incrementAndGet();
            }
        }
    }

    /**
     * Resolves one occurrence in order of cheapness: keep an already-downloaded row, copy the outcome
     * of an earlier duplicate in this group, reuse audio already known to the Store or the library,
     * and only then download with retries. Reused paths also get a one-time CoverArt enrichment.
     */
    private StoredTrack process(StoredTrack original, Map<String, StoredTrack> outcomes,
            Scope scope, IAudioDownloader downloader) throws Exception {
        if (StoredTrack.DOWNLOADED.equals(original.status())) {
            enrichCoverArt(new ExistingAudio(original.youtubeUrl(), original.localPath()),
                    original.track(), downloader);
            run.reused.incrementAndGet();
            return original;
        }
        StoredTrack shared = outcomes.get(original.track().identity());
        if (shared == null) shared = failedOutcomes.get(original.track().identity());
        if (shared == null) shared = savedOutcomes.get(original.track().identity());
        if (shared != null) {
            if (StoredTrack.DOWNLOADED.equals(shared.status())) run.reused.incrementAndGet();
            return new StoredTrack(original.key(), original.playlistUrl(), original.track(),
                    shared.youtubeUrl(), shared.localPath(), shared.status(), shared.errorCode(),
                    shared.returnCode(), shared.attemptRunId(), shared.attempts(), false, original.sourceProfile());
        }
        ExistingAudio cached = run.metrics.measureIo("audio_lookup", () -> {
            StoredTrack known = store.downloaded(original.track());
            return known == null ? library.existing(original.track())
                    : new ExistingAudio(known.youtubeUrl(), known.localPath());
        });
        if (cached != null) {
            enrichCoverArt(cached, original.track(), downloader);
            run.reused.incrementAndGet();
            return original.completed(cached.youtubeUrl(), cached.path());
        }
        return new TrackAttempt(original, scope, downloader).executeWithRetry();
    }

    /**
     * Embeds CoverArt into reused audio, once per path per run ({@code coverArtChecked}), and only when
     * the downloader supports it. Optional failures are swallowed so the audio checkpoint is kept,
     * but cancellation still escapes to the workflow's mandatory recovery publication.
     */
    private void enrichCoverArt(ExistingAudio audio, ProviderTrack track,
            IAudioDownloader downloader) throws Exception {
        if (!downloader.coverArtEnabled() || !coverArtChecked.add(audio.path())) return;
        try {
            run.metrics.measure("cover_art_enrich", () -> {
                library.enrichCoverArt(audio, track, downloader, run.cancellation);
                return null;
            });
        } catch (InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception unavailable) {
            run.cancellation.check();
        }
    }

    /** Publishes a "downloading" progress update naming the playlist, the current Track title and attempt number. */
    private void progress(Scope scope, String title, int attempt) {
        run.progress("downloading", scope.name(), scope.total(), title, attempt);
    }

    /**
     * Mutable state of the retry loop for one occurrence: the current stored row and the shared
     * {@link AudioSourceRecovery} (chosen audio URL, search variant, exclusions, fresh-download flag).
     * One instance is used per occurrence and is never shared between threads.
     */
    private final class TrackAttempt {
        private StoredTrack current;
        private final Scope scope;
        private final IAudioDownloader downloader;
        private final AudioSourceRecovery source;

        private TrackAttempt(StoredTrack track, Scope scope, IAudioDownloader downloader) {
            current = track;
            this.scope = scope;
            this.downloader = downloader;
            source = new AudioSourceRecovery(track.youtubeUrl());
        }

        /**
         * Runs the download under {@code DownloadRetryHandler}, resuming the attempt budget persisted
         * for this run. Before each attempt the incremented attempt count is checkpointed to the Store,
         * so a crash cannot grant extra attempts. Returns the downloaded row or a failed row with the
         * classified error code.
         */
        private StoredTrack executeWithRetry() throws Exception {
            int used = run.metrics.runId().equals(current.attemptRunId()) ? current.attempts() : 0;
            DownloadRetryHandler.Outcome<String> outcome = retry.run(used, this::execute, attempt -> {
                run.attempts.put(current.track().identity(), attempt);
                current = current.beginAttempt(run.metrics.runId());
                run.metrics.measureIo("store_checkpoint", () -> {
                    store.putTrack(current);
                    return null;
                });
                progress(scope, current.track().title(), attempt);
            }, this::recover, run.cancellation);
            return outcome.failure() == null ? current
                    : current.failed(source.url(), outcome.failure().code().value(), outcome.failure().returnCode());
        }

        /**
         * One attempt: search for an audio URL if none is known, download the file, save it into the
         * library, then record the downloaded row in the run's committed journal so publication can
         * include it even if the workflow later fails. Returns the saved audio path.
         */
        private String execute() throws Exception {
            String url = source.resolve((variant, excluded) -> run.metrics.measure("youtube_lookup",
                    () -> downloader.search(current.track(), variant, excluded)));
            File file = run.metrics.measure("audio_download",
                    () -> downloader.download(current.track(), url, source.fresh()));
            String path = run.metrics.measure("music_publish",
                    () -> library.save(file, current.track(), url));
            current = current.completed(url, path);
            run.committedTracks.put(current.key(), current);
            run.downloaded.incrementAndGet();
            return path;
        }

        /** Delegates the recovery decision for this occurrence's Track to the shared {@link AudioSourceRecovery}. */
        private boolean recover(DownloadRetryHandler.Strategy strategy, ImportFailure failure) throws Exception {
            return source.recover(strategy, failure, current.track(), downloader);
        }
    }
}
