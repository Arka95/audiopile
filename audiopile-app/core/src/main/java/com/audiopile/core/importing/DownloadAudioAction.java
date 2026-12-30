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
/** Downloads unique identities in bounded batches while preserving durable per-occurrence outcomes. */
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

    @Override public ImportStages.Downloaded execute(ImportStages.Prepared prepared) throws Exception {
        Map<String, List<StoredTrack>> identities = new LinkedHashMap<>();
        for (StoredTrack track : prepared.tracks()) {
            identities.computeIfAbsent(track.track().identity(), ignored -> new ArrayList<>()).add(track);
        }
        DownloadBatches.run(new ArrayList<>(identities.values()), parallelism,
                group -> processGroup(group, prepared), downloaders::cancel);
        return new ImportStages.Downloaded(prepared, run.summary(prepared.tracks().size()));
    }

    private void processGroup(List<StoredTrack> group, ImportStages.Prepared prepared) throws Exception {
        ProviderTrack track = group.get(0).track();
        Map<String, StoredTrack> outcomes = new HashMap<>();
        IAudioDownloader downloader = downloaders.open(track, percent -> {
            run.percentages.put(track.identity(), Math.max(0, Math.min(100, percent)));
            run.progress("downloading", prepared.playlist().name(), prepared.tracks().size(), track.title(),
                    run.attempts.getOrDefault(track.identity(), 0));
        });
        try (AutoCloseable owned = downloaders.ownsChildren() ? downloader : () -> {}) {
            for (StoredTrack original : group) {
                run.cancellation.check();
                progress(prepared, original.track().title(), 0);
                StoredTrack result = process(original, outcomes, prepared, downloader);
                run.metrics.measureIo("store_checkpoint", () -> {
                    store.putTrack(result);
                    return null;
                });
                outcomes.put(result.track().identity(), result);
                if (StoredTrack.FAILED.equals(result.status())) run.failed.incrementAndGet();
                run.percentages.remove(track.identity());
                run.completed.incrementAndGet();
            }
        }
    }

    private StoredTrack process(StoredTrack original, Map<String, StoredTrack> outcomes,
            ImportStages.Prepared prepared, IAudioDownloader downloader) throws Exception {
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
        return new TrackAttempt(original, prepared, downloader).executeWithRetry();
    }

    /** Enrich each reused path once while retaining successful audio checkpoints on optional failures.
     * Cancellation still escapes to the workflow's mandatory recovery publication.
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

    private void progress(ImportStages.Prepared prepared, String title, int attempt) {
        run.progress("downloading", prepared.playlist().name(), prepared.tracks().size(), title, attempt);
    }

    private final class TrackAttempt {
        private StoredTrack current;
        private final ImportStages.Prepared prepared;
        private final IAudioDownloader downloader;
        private final Set<String> excluded = new java.util.HashSet<>();
        private String url;
        private int variant;
        private boolean fresh;

        private TrackAttempt(StoredTrack track, ImportStages.Prepared prepared, IAudioDownloader downloader) {
            current = track;
            this.prepared = prepared;
            this.downloader = downloader;
            url = track.youtubeUrl();
        }

        private StoredTrack executeWithRetry() throws Exception {
            int used = run.metrics.runId().equals(current.attemptRunId()) ? current.attempts() : 0;
            DownloadRetryHandler.Outcome<String> outcome = retry.run(used, this::execute, attempt -> {
                run.attempts.put(current.track().identity(), attempt);
                current = current.beginAttempt(run.metrics.runId());
                run.metrics.measureIo("store_checkpoint", () -> {
                    store.putTrack(current);
                    return null;
                });
                progress(prepared, current.track().title(), attempt);
            }, this::recover, run.cancellation);
            return outcome.failure() == null ? current
                    : current.failed(url, outcome.failure().code().value(), outcome.failure().returnCode());
        }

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
            if (strategy == DownloadRetryHandler.Strategy.FRESH_DOWNLOAD) {
                fresh = downloader.quarantineInvalidSource();
                return fresh;
            }
            return strategy == DownloadRetryHandler.Strategy.BACKOFF;
        }
    }
}
