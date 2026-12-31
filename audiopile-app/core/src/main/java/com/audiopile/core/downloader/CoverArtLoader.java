package com.audiopile.core.downloader;

import com.audiopile.core.image.CoverArtResizer;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.model.ProviderTrack;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
/**
 * Fetches the optional CoverArt referenced by a Track and returns it normalized for embedding.
 * Responsible for bounded HTTPS I/O (redirect, size and time limits), per-job disk caching through
 * {@link Cache}, and prompt cancellation. A CoverArt that cannot be fetched is never fatal: the
 * Audio is still saved, just without a picture.
 */
final class CoverArtLoader implements AutoCloseable {
    /** Converts raw fetched image bytes into the size and format the Store embeds; failures are treated as a missing CoverArt. */
    interface INormalizer { byte[] normalize(byte[] image) throws IOException; }
    /** Runs one named step and records its time and whether it failed, so a missing CoverArt can be traced to a step. */
    interface ISteps { <T> T measure(String step, ImportMetrics.IOperation<T> operation) throws Exception; }
    private static final int MAX_DOWNLOAD = 2 * 1024 * 1024;
    // Shared sentinel for "no usable CoverArt"; cached so a failing URL is not refetched within the job.
    private static final byte[] MISSING = new byte[0];
    private final HttpAudioDownloader.IConnections connections;
    private final INormalizer normalizer;
    private final Cache cache;
    private final ICancellation stop;
    private final ISteps steps;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile HttpURLConnection active;

    /** Serialize same-URL requests and retain normalized images and misses for this job only.
     * Cancellation releases the slot without caching, so another child can retry.
     */
    static final class Cache implements AutoCloseable {
        private final File parent;
        private final Set<String> inFlight = new HashSet<>();
        private File directory;
        private boolean closed;

        /** Remember the parent directory only; the per-job temp directory is created lazily on first use. */
        Cache(File parent) { this.parent = parent; }

        /**
         * Return the cached bytes for the key, or run the operation once and cache its result as a file named by the key's hash.
         * Concurrent callers for the same key wait (polling the cancellation check every 100 ms) instead of fetching twice;
         * a failed or cancelled operation writes nothing and releases the slot, and a failed write removes its partial file.
         */
        byte[] get(String key, DownloadRetryHandler.IOperation<byte[]> operation,
                ICancellation check) throws Exception {
            String name = StableIds.hash(key);
            File entry;
            synchronized (this) {
                while (inFlight.contains(name)) {
                    check.check();
                    wait(100);
                }
                check.check();
                if (closed) throw new IOException("Cover art cache is closed.");
                if (directory == null) {
                    Files.createDirectories(parent.toPath());
                    directory = Files.createTempDirectory(parent.toPath(), "cover-art-").toFile();
                }
                entry = new File(directory, name);
                if (entry.isFile()) return Files.readAllBytes(entry.toPath());
                inFlight.add(name);
            }
            try {
                byte[] image = operation.run();
                check.check();
                synchronized (this) {
                    if (closed) throw new IOException("Cover art cache is closed.");
                    try {
                        Files.write(entry.toPath(), image);
                    } catch (IOException failure) {
                        try { Files.deleteIfExists(entry.toPath()); }
                        catch (IOException cleanup) { failure.addSuppressed(cleanup); }
                        throw failure;
                    }
                }
                return image;
            } finally {
                synchronized (this) {
                    inFlight.remove(name);
                    notifyAll();
                }
            }
        }

        /** Mark the cache closed, wake any waiters, and delete the temp directory with its files; later gets fail. */
        @Override public synchronized void close() throws IOException {
            closed = true;
            notifyAll();
            if (directory == null) return;
            File[] files = directory.listFiles();
            if (files == null) throw new IOException("Unable to list the cover art cache.");
            for (File file : files) Files.deleteIfExists(file.toPath());
            Files.deleteIfExists(directory.toPath());
        }
    }

    /** Wire the loader to its HTTP connection factory, image normalizer, shared job cache, the job's cancellation check and step recording. */
    CoverArtLoader(HttpAudioDownloader.IConnections connections, INormalizer normalizer,
            Cache cache, ICancellation stop, ISteps steps) {
        this.connections = connections;
        this.normalizer = normalizer;
        this.cache = cache;
        this.stop = stop;
        this.steps = steps;
    }

    /** Fetch only cover art references already supplied by playlist metadata.
     * Prefer the audio's image and fall back to the playlist cover when it is unavailable.
     */
    byte[] load(ProviderTrack track) throws InterruptedException {
        check();
        byte[] image = optional(track.coverArtUrl(), () -> normalize(track.coverArtUrl()));
        if (image.length == 0) {
            image = optional(track.playlistCoverArtUrl(), () -> normalize(track.playlistCoverArtUrl()));
        }
        check();
        return image.length == 0 ? null : image;
    }

    /** Cache successful normalized images and bounded misses without converting cancellation to a miss.
     * Optional network/format failures leave the audio usable and can be retried by a later sync.
     */
    private byte[] optional(String key, DownloadRetryHandler.IOperation<byte[]> operation) throws InterruptedException {
        if (key.isBlank()) return MISSING;
        check();
        try {
            return cache.get(key, () -> {
                try { return operation.run(); }
                catch (InterruptedException interrupted) { throw interrupted; }
                catch (Exception unavailable) { check(); return MISSING; }
            }, this::check);
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (Exception unavailable) {
            check();
            return MISSING;
        }
    }

    /**
     * Fetch the URL and normalize it, rejecting an empty result or one above the embeddable size cap.
     * Throws on any problem so the caller can cache the failure as a miss; the failed step is counted in the metrics.
     */
    private byte[] normalize(String url) throws Exception {
        byte[] source = steps.measure("cover_art_fetch", () -> fetch(url));
        byte[] image = steps.measure("cover_art_resize", () -> normalizer.normalize(source));
        if (image.length == 0 || image.length > CoverArtResizer.MAX_BYTES) {
            throw new IOException("The normalized cover art size is invalid.");
        }
        check();
        return image;
    }

    /** Follow at most three HTTPS redirects inside one deadline and a two-megabyte response limit.
     * Each owned connection is disconnected both on normal completion and explicit cancellation.
     */
    private byte[] fetch(String url) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        String current = url;
        for (int redirects = 0; redirects <= 3; redirects++) {
            check();
            URI uri = URI.create(current);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null) throw new IOException("The cover art URL is invalid.");
            HttpURLConnection connection = connections.open(current);
            active = connection;
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(timeout(deadline));
                connection.setReadTimeout(timeout(deadline));
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android; Audiopile)");
                connection.setRequestProperty("Accept", "image/*");
                check();
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("The cover art redirect is missing.");
                    current = uri.resolve(location).toString();
                    continue;
                }
                if (status != 200 || connection.getContentLengthLong() > MAX_DOWNLOAD) {
                    throw new IOException("The cover art response is unavailable or too large.");
                }
                return read(connection, deadline);
            } finally {
                connection.disconnect();
                if (active == connection) active = null;
            }
        }
        throw new IOException("The cover art redirected too many times.");
    }

    /**
     * Read the response body in 16 KiB chunks, failing once it passes the download limit.
     * The read timeout is recomputed before every chunk so the whole fetch stays inside its overall deadline.
     */
    private byte[] read(HttpURLConnection connection, long deadline) throws Exception {
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16_384];
            while (true) {
                check();
                connection.setReadTimeout(timeout(deadline));
                int bytes = input.read(buffer);
                if (bytes < 0) break;
                if (output.size() + bytes > MAX_DOWNLOAD) throw new IOException("The cover art is too large.");
                output.write(buffer, 0, bytes);
            }
            return output.toByteArray();
        }
    }

    /** Milliseconds left until the nanoTime deadline, capped at 5 s per socket operation; throws once the deadline has passed. */
    private static int timeout(long deadline) throws java.net.SocketTimeoutException {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (remaining <= 0) throw new java.net.SocketTimeoutException("The cover art request timed out.");
        return (int) Math.min(remaining, 5_000);
    }

    /** Throw InterruptedException if this loader was closed or the thread interrupted, then defer to the job's cancellation check. */
    private void check() throws InterruptedException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        stop.check();
    }

    /** Cancel the loader and disconnect the in-flight connection so a blocked read aborts immediately; the shared Cache is not closed here. */
    @Override public void close() {
        cancelled.set(true);
        HttpURLConnection connection = active;
        if (connection != null) connection.disconnect();
    }
}
