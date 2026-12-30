package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IProgressListener;
import com.audiopile.core.model.ImportProgress;

import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
/**
 * State shared by the three workflow steps of one import run: the metrics and cancellation handle,
 * the progress listener, thread-safe counters and per-Track progress/attempt maps updated by parallel
 * downloads, and the journal of Tracks committed during this run. The journal lets the publish step
 * include finished Audio even when the run later fails or is cancelled.
 */
final class ImportRun {
    final ImportMetrics metrics;
    final ICancellation cancellation;
    private final IProgressListener listener;
    final AtomicInteger downloaded = new AtomicInteger();
    final AtomicInteger reused = new AtomicInteger();
    final AtomicInteger failed = new AtomicInteger();
    final Set<String> failedPlaylists = ConcurrentHashMap.newKeySet();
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

    /** Remembers the playlist produced by the import step so a later recovery publication can use it. */
    void prepared(ImportStages.Prepared prepared) { playlist = prepared.playlist(); }

    /** True when no Track of the playlist {@code url} failed to download in this run, which gates stamping its sync time. */
    boolean completedWithoutFailure(String url) { return !failedPlaylists.contains(url); }

    /** Builds the publication input from the latest known playlist (possibly absent) and the committed journal. */
    ImportStages.PublicationRequest publication() {
        return new ImportStages.PublicationRequest(Optional.ofNullable(playlist), committedTracks);
    }

    /** Snapshots the counters into a {@code DownloadSummary} for the given total number of occurrences. */
    ImportStages.DownloadSummary summary(int total) {
        return new ImportStages.DownloadSummary(
                total, completed.get(), downloaded.get(), reused.get(), failed.get());
    }

    /**
     * Sends the listener a progress snapshot of the current stage, the counters and the Track being
     * worked on. The percentage is the plain sum of the in-flight per-Track percentages; it is not
     * averaged across parallel downloads.
     */
    void progress(String stage, String name, int total, String title, int attempt) {
        listener.update(new ImportProgress(stage, name, total, completed.get(), downloaded.get(),
                reused.get(), failed.get(), title, attempt,
                percentages.values().stream().mapToInt(Integer::intValue).sum()));
    }

    /**
     * Wraps a step so its whole execution is timed under {@code name} by the run's metrics. Timing
     * lives here at the workflow boundary, so steps carry no timers or IDs, and the nested I/O
     * spans recorded inside a step stay distinct from the step's own time.
     */
    <I, O> IImportAction<I, O> measured(String name, IImportAction<I, O> action) {
        return input -> metrics.measure(name, () -> action.execute(input));
    }
}
