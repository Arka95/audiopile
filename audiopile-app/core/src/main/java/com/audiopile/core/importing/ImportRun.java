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
import java.util.function.IntSupplier;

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
    volatile boolean downloadsCompleted;
    private final Set<String> finishedPlaylists = ConcurrentHashMap.newKeySet();
    final Map<String, Integer> percentages = new ConcurrentHashMap<>();
    final Map<String, Integer> attempts = new ConcurrentHashMap<>();
    final Map<String, StoredTrack> committedTracks = new ConcurrentHashMap<>();
    private volatile StoredPlaylist playlist;
    /** When set, the job-wide Track total reported by every progress update, instead of the per-step value. */
    volatile IntSupplier jobTotal;
    /** Playlists of a multi-playlist job that have ended (published or failed), and how many the job covers; 0 for one playlist. */
    final AtomicInteger playlistsFinished = new AtomicInteger();
    volatile int playlistsTotal;

    ImportRun(ImportMetrics metrics, ICancellation cancellation,
            IProgressListener listener, StoredPlaylist existing) {
        this.metrics = metrics;
        this.cancellation = cancellation;
        this.listener = listener;
        playlist = existing;
    }

    /** Remembers the playlist produced by the import step so a later recovery publication can use it. */
    void prepared(ImportStages.Prepared prepared) { playlist = prepared.playlist(); }

    /** Records that every download of the playlist {@code url} has ended, so its publication may stamp the sync time. */
    void finishDownloads(String url) { finishedPlaylists.add(url); }

    /** Whether the downloads of the playlist {@code url} (or of the whole run) ended without being cut short. */
    boolean downloadsCompleted(String url) { return downloadsCompleted || finishedPlaylists.contains(url); }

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
     * averaged across parallel downloads. A multi-playlist job sets {@code jobTotal}, so a step that knows only
     * its own playlist (publishing) cannot replace the job-wide total.
     */
    void progress(String stage, String name, int total, String title, int attempt) {
        IntSupplier overall = jobTotal;
        listener.update(new ImportProgress(stage, name, overall == null ? total : overall.getAsInt(),
                completed.get(), downloaded.get(),
                reused.get(), failed.get(), title, attempt,
                percentages.values().stream().mapToInt(Integer::intValue).sum(),
                playlistsFinished.get(), playlistsTotal));
    }

    /**
     * Tells the listener that a multi-playlist PARSE stage starts reading the link {@code url} (its canonical
     * address). The playlist name is not known before the read, so it is left empty and the address travels in
     * the title; a caller that already knows the name can look it up by {@code url}. The update carries the same
     * run-wide counters as every other update.
     */
    void reading(String url) {
        progress("reading_playlist", "", 0, url, 0);
    }

    /** Records that one playlist of a multi-playlist job has ended and tells the listener the new count. */
    void playlistFinished() {
        playlistsFinished.incrementAndGet();
        progress("playlist_finished", "", 0, "", 0);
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
