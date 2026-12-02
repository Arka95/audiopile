package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Run-scoped lifecycle, progress and committed-audio journal shared by workflow actions. */
final class ImportRun {
    final ImportMetrics metrics;
    final SongRetryHandler.Cancellation cancellation;
    private final ImportWorkflow.ProgressListener listener;
    final AtomicInteger downloaded = new AtomicInteger();
    final AtomicInteger reused = new AtomicInteger();
    final AtomicInteger failed = new AtomicInteger();
    final AtomicInteger completed = new AtomicInteger();
    boolean downloadsCompleted;
    final Map<String, Integer> percentages = new ConcurrentHashMap<>();
    final Map<String, Integer> attempts = new ConcurrentHashMap<>();
    final Map<String, CatalogSong> committedSongs = new ConcurrentHashMap<>();
    private CatalogPlaylist playlist;

    ImportRun(ImportMetrics metrics, SongRetryHandler.Cancellation cancellation,
            ImportWorkflow.ProgressListener listener, CatalogPlaylist existing) {
        this.metrics = metrics;
        this.cancellation = cancellation;
        this.listener = listener;
        playlist = existing;
    }

    void prepared(ImportContracts.Prepared prepared) { playlist = prepared.playlist(); }

    ImportContracts.PublicationRequest publication() {
        return new ImportContracts.PublicationRequest(Optional.ofNullable(playlist), committedSongs);
    }

    ImportContracts.DownloadSummary summary(int total) {
        return new ImportContracts.DownloadSummary(
                total, completed.get(), downloaded.get(), reused.get(), failed.get());
    }

    void progress(String stage, String name, int total, String title, int attempt) {
        listener.update(new ImportWorkflow.Progress(stage, name, total, completed.get(), downloaded.get(),
                reused.get(), failed.get(), title, attempt,
                percentages.values().stream().mapToInt(Integer::intValue).sum()));
    }

    /** Measure every action at the workflow boundary without adding IDs or timers to the actions.
     * Nested I/O spans remain distinct from the overall workflow wall time.
     */
    <I, O> ImportAction<I, O> measured(String name, ImportAction<I, O> action) {
        return input -> metrics.measure(name, () -> action.execute(input));
    }
}
