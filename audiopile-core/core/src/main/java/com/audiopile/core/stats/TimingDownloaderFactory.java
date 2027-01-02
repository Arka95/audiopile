package com.audiopile.core.stats;

import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * Decorates an {@link IAudioDownloaderFactory} so every {@code download} call of the downloaders it opens is
 * timed and reported as a {@link DownloadTiming}, without the download code knowing about stats. Searching,
 * quarantine and CoverArt calls pass through untimed. A cancelled download (an {@link InterruptedException})
 * is not an attempt outcome and is not reported. The timings of concurrent downloads are numbered by one shared
 * counter in the order the attempts finish.
 */
public final class TimingDownloaderFactory implements IAudioDownloaderFactory {
    private final IAudioDownloaderFactory delegate;
    private final Consumer<DownloadTiming> sink;
    private final Function<Throwable, String> errorCodes;
    private final AtomicInteger sequence = new AtomicInteger();

    /**
     * @param sink receives each finished attempt; it must not throw into the download
     * @param errorCodes maps a failure to the safe code stored with the timing
     */
    public TimingDownloaderFactory(IAudioDownloaderFactory delegate, Consumer<DownloadTiming> sink,
            Function<Throwable, String> errorCodes) {
        this.delegate = delegate;
        this.sink = sink;
        this.errorCodes = errorCodes;
    }

    /** Opens the delegate's downloader for the Track and wraps it. */
    @Override public IAudioDownloader open(ProviderTrack track, IntConsumer percent) throws Exception {
        return new Timed(delegate.open(track, percent));
    }

    /** Cancels the delegate's downloaders. */
    @Override public void cancel() { delegate.cancel(); }

    /** One downloader whose download calls are timed; its call counter gives the attempt number of the Track. */
    private final class Timed implements IAudioDownloader {
        private final IAudioDownloader inner;
        private int attempts;

        private Timed(IAudioDownloader inner) { this.inner = inner; }

        @Override public String search(ProviderTrack track, int variant, Set<String> excluded) throws Exception {
            return inner.search(track, variant, excluded);
        }

        /** Times the delegate's download and reports it as DOWNLOADED, or FAILED with the classified error code. */
        @Override public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
            int attempt = ++attempts;
            long start = System.nanoTime();
            try {
                File file = inner.download(track, url, fresh);
                report(DownloadTiming.Outcome.DOWNLOADED, start, attempt, "");
                return file;
            } catch (InterruptedException cancelled) {
                throw cancelled;
            } catch (Exception | Error failure) {
                report(DownloadTiming.Outcome.FAILED, start, attempt, errorCodes.apply(failure));
                throw failure;
            }
        }

        @Override public boolean quarantineInvalidSource() throws Exception { return inner.quarantineInvalidSource(); }
        @Override public boolean coverArtEnabled() { return inner.coverArtEnabled(); }
        @Override public byte[] coverArt(ProviderTrack track) throws Exception { return inner.coverArt(track); }
        @Override public void close() throws Exception { inner.close(); }

        /** Sends the finished attempt to the sink with the next sequence number. */
        private void report(DownloadTiming.Outcome outcome, long startNanos, int attempt, String errorCode) {
            sink.accept(new DownloadTiming(sequence.incrementAndGet(), outcome,
                    (System.nanoTime() - startNanos) / 1_000_000, attempt, errorCode));
        }
    }
}
