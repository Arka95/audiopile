package com.audiopile.core.downloader;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
/**
 * Owns job-scoped YouTube downloads and settings while the Java SDK shares only stateless HTTP configuration.
 * Cancellation affects this factory's extraction threads and media connections, never another job.
 * Responsible for creating and tracking {@link YouTubeAudioDownloader} children, the shared per-job CoverArt cache,
 * optional stage timing, and the peak number of concurrent operations; closing it cancels and releases every child.
 */
public final class YouTubeAudioDownloaderFactory implements IAudioDownloaderFactory, AutoCloseable {
    private final File parent;
    private final String runId;
    private final AudioSettings settings;
    private final ICancellation stop;
    private final DownloaderEngines engines;
    private final CoverArtLoader.Cache coverArtCache;
    private final Set<YouTubeAudioDownloader> children = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicInteger active = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();
    private final ImportMetrics metrics;

    /** Production factory; {@code metrics} may be {@code null} when timings are not wanted. */
    public YouTubeAudioDownloaderFactory(File parent, String runId, AudioSettings settings, ICancellation stop,
            ImportMetrics metrics) {
        this(parent, runId, settings, stop, DownloaderEngines.standard(), metrics);
    }

    /** Test seam: same as the production constructor but with substitutable engines; the CoverArt cache lives under {@code parent}. */
    YouTubeAudioDownloaderFactory(File parent, String runId, AudioSettings settings, ICancellation stop,
            DownloaderEngines engines, ImportMetrics metrics) {
        this.parent = parent;
        this.runId = runId;
        this.settings = settings;
        this.stop = stop;
        this.engines = engines;
        this.coverArtCache = new CoverArtLoader.Cache(parent);
        this.metrics = metrics;
    }

    File workDirectory() { return parent; }
    String runId() { return runId; }
    AudioSettings settings() { return settings; }
    DownloaderEngines engines() { return engines; }
    CoverArtLoader.Cache coverArtCache() { return coverArtCache; }
    boolean isCancelled() { return cancelled.get(); }
    int peakOperations() { return peak.get(); }

    /** Time the operation under the stage name when metrics are enabled; otherwise run it directly with no overhead. */
    <T> T measure(String stage, ImportMetrics.IOperation<T> operation) throws Exception {
        return metrics == null ? operation.run() : metrics.measure(stage, operation);
    }

    /** Count a child operation as active and raise the recorded peak if this is the most concurrent so far (atomic max). */
    void operationStarted() { peak.accumulateAndGet(active.incrementAndGet(), Math::max); }

    /** Count a child operation as no longer active; paired with {@link #operationStarted()} in a finally block. */
    void operationFinished() { active.decrementAndGet(); }

    /** Stop tracking a closed child so close() of the factory does not close it twice. */
    void release(YouTubeAudioDownloader child) { children.remove(child); }

    /**
     * Create and register a child downloader after checking cancellation. Registering before the second cancelled check means
     * a concurrent {@link #cancel()} either sees the child in the set or the child is cancelled here, never missed.
     */
    private YouTubeAudioDownloader child(ICancellation stop, IntConsumer progress) throws InterruptedException {
        stop.check();
        if (cancelled.get()) throw new InterruptedException();
        YouTubeAudioDownloader child = new YouTubeAudioDownloader(this, stop, progress);
        children.add(child);
        if (cancelled.get()) child.cancel();
        return child;
    }

    /** Open a per-Track downloader whose cancellation is the job's stop check and whose progress goes to the given consumer. */
    @Override public IAudioDownloader open(ProviderTrack track, IntConsumer progress) throws Exception {
        return child(stop, progress);
    }

    /** Read a playlist with a short-lived child that stops on either the job's or the caller's cancellation, and is closed afterwards. */
    public ProviderPlaylist readPlaylist(PlaylistLink playlist, ICancellation cancellation) throws Exception {
        try (YouTubeAudioDownloader child = child(() -> { stop.check(); cancellation.check(); }, ignored -> {})) {
            return child.readPlaylist(playlist);
        }
    }

    /** Read one video's Track data with a short-lived child, stopping and closing like {@link #readPlaylist}. */
    public ProviderTrack readAudio(String url, ICancellation cancellation) throws Exception {
        try (YouTubeAudioDownloader child = child(() -> { stop.check(); cancellation.check(); }, ignored -> {})) {
            return child.readAudio(url);
        }
    }

    /** Flag the factory cancelled and cancel every live child; only this job's connections and threads are affected. */
    @Override public void cancel() {
        cancelled.set(true);
        for (YouTubeAudioDownloader child : children) child.cancel();
    }

    /**
     * Cancel, close every child, then delete the CoverArt cache. All close failures are collected: the first is thrown
     * and later ones are attached as suppressed, so one failing cleanup does not skip the rest.
     */
    @Override public void close() throws IOException {
        cancel();
        IOException failure = null;
        for (YouTubeAudioDownloader child : children) {
            try { child.close(); } catch (IOException error) {
                if (failure == null) failure = error; else failure.addSuppressed(error);
            }
        }
        try { coverArtCache.close(); } catch (IOException error) {
            if (failure == null) failure = error; else failure.addSuppressed(error);
        }
        if (failure != null) throw failure;
    }
}
