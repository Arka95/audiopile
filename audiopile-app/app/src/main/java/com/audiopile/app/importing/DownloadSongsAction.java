package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Downloads unique identities in bounded batches while preserving durable per-occurrence outcomes. */
final class DownloadSongsAction implements ImportAction<ImportContracts.Prepared, ImportContracts.Downloaded> {
    private final CatalogStore store;
    private final ImportWorkflow.DownloaderFactory downloaders;
    private final int parallelism;
    private final ImportWorkflow.Library library;
    private final SongRetryHandler retry;
    private final ImportRun run;
    private final Set<String> artworkChecked = java.util.concurrent.ConcurrentHashMap.newKeySet();

    DownloadSongsAction(CatalogStore store, ImportWorkflow.DownloaderFactory downloaders, int parallelism,
            ImportWorkflow.Library library, SongRetryHandler retry, ImportRun run) {
        this.store = store;
        this.downloaders = downloaders;
        this.parallelism = parallelism;
        this.library = library;
        this.retry = retry;
        this.run = run;
    }

    @Override public ImportContracts.Downloaded execute(ImportContracts.Prepared prepared) throws Exception {
        Map<String, List<CatalogSong>> identities = new LinkedHashMap<>();
        for (CatalogSong song : prepared.songs()) {
            identities.computeIfAbsent(song.track().identity(), ignored -> new ArrayList<>()).add(song);
        }
        DownloadBatches.run(new ArrayList<>(identities.values()), parallelism,
                group -> processGroup(group, prepared), downloaders::cancel);
        return new ImportContracts.Downloaded(prepared, run.summary(prepared.songs().size()));
    }

    private void processGroup(List<CatalogSong> group, ImportContracts.Prepared prepared) throws Exception {
        RemoteTrack track = group.get(0).track();
        Map<String, CatalogSong> outcomes = new HashMap<>();
        ImportWorkflow.Downloader downloader = downloaders.open(track, percent -> {
            run.percentages.put(track.identity(), Math.max(0, Math.min(100, percent)));
            run.progress("downloading", prepared.playlist().name(), prepared.songs().size(), track.title(),
                    run.attempts.getOrDefault(track.identity(), 0));
        });
        try (AutoCloseable owned = downloaders.ownsChildren() ? downloader : () -> {}) {
            for (CatalogSong original : group) {
                run.cancellation.check();
                progress(prepared, original.track().title(), 0);
                CatalogSong result = process(original, outcomes, prepared, downloader);
                run.metrics.measureIo("catalog_checkpoint", () -> {
                    store.putSong(result);
                    return null;
                });
                outcomes.put(result.track().identity(), result);
                if (CatalogSong.FAILED.equals(result.status())) run.failed.incrementAndGet();
                run.percentages.remove(track.identity());
                run.completed.incrementAndGet();
            }
        }
    }

    private CatalogSong process(CatalogSong original, Map<String, CatalogSong> outcomes,
            ImportContracts.Prepared prepared, ImportWorkflow.Downloader downloader) throws Exception {
        if (CatalogSong.DOWNLOADED.equals(original.status())) {
            enrichArtwork(new ImportWorkflow.ExistingAudio(original.youtubeUrl(), original.localPath()),
                    original.track(), downloader);
            run.reused.incrementAndGet();
            return original;
        }
        CatalogSong shared = outcomes.get(original.track().identity());
        if (shared != null) {
            if (CatalogSong.DOWNLOADED.equals(shared.status())) run.reused.incrementAndGet();
            return new CatalogSong(original.key(), original.playlistUrl(), original.track(),
                    shared.youtubeUrl(), shared.localPath(), shared.status(), shared.errorCode(),
                    shared.returnCode(), shared.attemptRunId(), shared.attempts(), false, original.sourceProfile());
        }
        ImportWorkflow.ExistingAudio cached = run.metrics.measureIo("audio_lookup", () -> {
            CatalogSong known = store.downloaded(original.track());
            return known == null ? library.existing(original.track())
                    : new ImportWorkflow.ExistingAudio(known.youtubeUrl(), known.localPath());
        });
        if (cached != null) {
            enrichArtwork(cached, original.track(), downloader);
            run.reused.incrementAndGet();
            return original.completed(cached.youtubeUrl(), cached.path());
        }
        return new SongAttempt(original, prepared, downloader).executeWithRetry();
    }

    /** Enrich each reused path once while retaining successful audio checkpoints on optional failures.
     * Cancellation still escapes to the workflow's mandatory recovery publication.
     */
    private void enrichArtwork(ImportWorkflow.ExistingAudio audio, RemoteTrack track,
            ImportWorkflow.Downloader downloader) throws Exception {
        if (!downloader.artworkEnabled() || !artworkChecked.add(audio.path())) return;
        try {
            run.metrics.measure("artwork_enrich", () -> {
                library.enrichArtwork(audio, track, downloader, run.cancellation);
                return null;
            });
        } catch (InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception unavailable) {
            run.cancellation.check();
        }
    }

    private void progress(ImportContracts.Prepared prepared, String title, int attempt) {
        run.progress("downloading", prepared.playlist().name(), prepared.songs().size(), title, attempt);
    }

    private final class SongAttempt {
        private CatalogSong current;
        private final ImportContracts.Prepared prepared;
        private final ImportWorkflow.Downloader downloader;
        private final Set<String> excluded = new java.util.HashSet<>();
        private String url;
        private int variant;
        private boolean fresh;

        private SongAttempt(CatalogSong song, ImportContracts.Prepared prepared, ImportWorkflow.Downloader downloader) {
            current = song;
            this.prepared = prepared;
            this.downloader = downloader;
            url = song.youtubeUrl();
        }

        private CatalogSong executeWithRetry() throws Exception {
            int used = run.metrics.runId().equals(current.attemptRunId()) ? current.attempts() : 0;
            SongRetryHandler.Outcome<String> outcome = retry.run(used, this::execute, attempt -> {
                run.attempts.put(current.track().identity(), attempt);
                current = current.beginAttempt(run.metrics.runId());
                run.metrics.measureIo("catalog_checkpoint", () -> {
                    store.putSong(current);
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
            run.committedSongs.put(current.key(), current);
            run.downloaded.incrementAndGet();
            return path;
        }

        private boolean recover(SongRetryHandler.Strategy strategy, ImportFailure failure) throws Exception {
            if (strategy == SongRetryHandler.Strategy.AUDIO_SEARCH) {
                if (current.track().title().isBlank()) return false;
                if (failure.code() == ImportFailure.Code.AUTH_REQUIRED && !url.isBlank()) {
                    excluded.add(url);
                    url = "";
                    fresh = false;
                }
                variant++;
                return true;
            }
            if (strategy == SongRetryHandler.Strategy.FRESH_DOWNLOAD) {
                fresh = downloader.quarantineInvalidSource();
                return fresh;
            }
            return strategy == SongRetryHandler.Strategy.BACKOFF;
        }
    }
}
