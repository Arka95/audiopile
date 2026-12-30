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
 * in bounded parallel batches, and every occurrence's outcome (downloaded, reused or failed) is
 * checkpointed to the Store as soon as it is known so an interrupted run can resume.
 */
final class DownloadAudioAction implements IImportAction<ImportStages.Prepared, ImportStages.Downloaded> {
    private final IPlaylistStore store;
    private final IAudioDownloaderFactory downloaders;
    private final int parallelism;
    private final IImportLibrary library;
    private final DownloadRetryHandler retry;
    private final ImportRun run;
    private final Set<String> coverArtChecked = java.util.concurrent.ConcurrentHashMap.newKeySet();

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
        Map<String, List<StoredTrack>> identities = new LinkedHashMap<>();
        for (StoredTrack track : prepared.tracks()) {
            identities.computeIfAbsent(track.track().identity(), ignored -> new ArrayList<>()).add(track);
        }
        downloadGroups(new ArrayList<>(identities.values()),
                new Scope(prepared.playlist().name(), prepared.tracks().size()));
        return new ImportStages.Downloaded(prepared, run.summary(prepared.tracks().size()));
    }

    /** What progress updates report while groups download: a display name and the number of occurrences in the whole run. */
    record Scope(String name, int total) {}

    /**
     * Downloads already grouped occurrences (one group per Track identity, which may span several
     * playlists) through {@code DownloadBatches}, so each identity is fetched once and every occurrence is
     * checkpointed. Counters in the run accumulate across calls, which lets the multi-playlist job feed
     * the identities page by page.
     */
    void downloadGroups(List<List<StoredTrack>> groups, Scope scope) throws Exception {
        DownloadBatches.run(groups, parallelism, group -> processGroup(group, scope), downloaders::cancel);
    }

    /**
     * Processes the occurrences of one Track identity sequentially with a single downloader that is
     * closed afterwards. Each result is written to the Store before the next occurrence starts, and
     * later duplicates reuse earlier outcomes from this group, so audio is fetched at most once.
     */
    private void processGroup(List<StoredTrack> group, Scope scope) throws Exception {
        ProviderTrack track = group.get(0).track();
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
                run.metrics.measureIo("store_checkpoint", () -> {
                    store.putTrack(result);
                    return null;
                });
                outcomes.put(result.track().identity(), result);
                if (StoredTrack.FAILED.equals(result.status())) {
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
     * Mutable state of the retry loop for one occurrence: the current stored row, the chosen audio
     * URL, the search variant, URLs excluded after auth failures or repeated access-denied failures, the URLs already
     * retried with a new stream link, and whether the next download must be fresh. One instance is used per
     * occurrence and is never shared between threads.
     */
    private final class TrackAttempt {
        private StoredTrack current;
        private final Scope scope;
        private final IAudioDownloader downloader;
        private final Set<String> excluded = new java.util.HashSet<>();
        private final Set<String> retriedWithNewLink = new java.util.HashSet<>();
        private String url;
        private int variant;
        private boolean fresh;

        private TrackAttempt(StoredTrack track, Scope scope, IAudioDownloader downloader) {
            current = track;
            this.scope = scope;
            this.downloader = downloader;
            url = track.youtubeUrl();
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
                    : current.failed(url, outcome.failure().code().value(), outcome.failure().returnCode());
        }

        /**
         * One attempt: search for an audio URL if none is known, download the file, save it into the
         * library, then record the downloaded row in the run's committed journal so publication can
         * include it even if the workflow later fails. Returns the saved audio path.
         */
        private String execute() throws Exception {
            if (url.isBlank()) {
                url = run.metrics.measure("youtube_lookup",
                        () -> downloader.search(current.track(), variant, excluded));
            }
            File file = run.metrics.measure("audio_download",
                    () -> downloader.download(current.track(), url, fresh));
            String path = run.metrics.measure("music_publish",
                    () -> library.save(file, current.track(), url));
            current = current.completed(url, path);
            run.committedTracks.put(current.key(), current);
            run.downloaded.incrementAndGet();
            return path;
        }

        /**
         * Prepares the next attempt for the strategy chosen by the retry handler. AUDIO_SEARCH moves to the
         * next search variant (dropping and excluding the URL when the source demanded sign-in).
         * NEW_STREAM_LINK handles a refused stream link (HTTP 403): the first refusal keeps the URL so the
         * downloader extracts a new link for the same video; a second refusal for the same URL excludes it
         * and searches another video. FRESH_DOWNLOAD quarantines the invalid source and forces a fresh
         * download, and BACKOFF just waits. Returns false when retrying cannot help (untitled Track in a
         * search, nothing to quarantine).
         */
        private boolean recover(DownloadRetryHandler.Strategy strategy, ImportFailure failure) throws Exception {
            if (strategy == DownloadRetryHandler.Strategy.AUDIO_SEARCH) {
                if (current.track().title().isBlank()) return false;
                if (failure.code() == ImportFailure.Code.AUTH_REQUIRED && !url.isBlank()) {
                    excluded.add(url);
                    url = "";
                    fresh = false;
                }
                variant++;
                return true;
            }
            if (strategy == DownloadRetryHandler.Strategy.NEW_STREAM_LINK) {
                if (!url.isBlank() && retriedWithNewLink.add(url)) return true;
                if (current.track().title().isBlank()) return false;
                if (!url.isBlank()) excluded.add(url);
                url = "";
                fresh = false;
                variant++;
                return true;
            }
            if (strategy == DownloadRetryHandler.Strategy.FRESH_DOWNLOAD) {
                fresh = downloader.quarantineInvalidSource();
                return fresh;
            }
            return strategy == DownloadRetryHandler.Strategy.BACKOFF;
        }
    }
}
