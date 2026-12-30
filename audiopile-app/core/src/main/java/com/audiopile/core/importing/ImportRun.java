package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.model.ImportProgress;

import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
/** Run-scoped lifecycle, progress and committed-audio journal shared by workflow actions. */
final class ImportRun {
    final ImportMetrics metrics;
    final ICancellation cancellation;
    private final IProgressListener listener;
    final AtomicInteger downloaded = new AtomicInteger();
    final AtomicInteger reused = new AtomicInteger();
    final AtomicInteger failed = new AtomicInteger();
    final AtomicInteger completed = new AtomicInteger();
    boolean downloadsCompleted;
    final Map<String, Integer> percentages = new ConcurrentHashMap<>();
    final Map<String, Integer> attempts = new ConcurrentHashMap<>();
    final Map<String, StoredTrack> committedTracks = new ConcurrentHashMap<>();
    private StoredPlaylist playlist;

    ImportRun(ImportMetrics metrics, ICancellation cancellation,
            IProgressListener listener, StoredPlaylist existing) {
        this.metrics = metrics;
        this.cancellation = cancellation;
        this.listener = listener;
        playlist = existing;
    }

    void prepared(ImportStages.Prepared prepared) { playlist = prepared.playlist(); }

    ImportStages.PublicationRequest publication() {
        return new ImportStages.PublicationRequest(Optional.ofNullable(playlist), committedTracks);
    }

    ImportStages.DownloadSummary summary(int total) {
        return new ImportStages.DownloadSummary(
                total, completed.get(), downloaded.get(), reused.get(), failed.get());
    }

    void progress(String stage, String name, int total, String title, int attempt) {
        listener.update(new ImportProgress(stage, name, total, completed.get(), downloaded.get(),
                reused.get(), failed.get(), title, attempt,
                percentages.values().stream().mapToInt(Integer::intValue).sum()));
    }

    /** Measure every action at the workflow boundary without adding IDs or timers to the actions.
     * Nested I/O spans remain distinct from the overall workflow wall time.
     */
    <I, O> IImportAction<I, O> measured(String name, IImportAction<I, O> action) {
        return input -> metrics.measure(name, () -> action.execute(input));
    }
}
