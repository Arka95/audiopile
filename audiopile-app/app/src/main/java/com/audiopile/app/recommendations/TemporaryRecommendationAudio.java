package com.audiopile.app.recommendations;

import com.audiopile.app.importing.SongRetryHandler;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import java.util.function.IntConsumer;

/** Retains at most twenty validated temporary recordings, with leased playback/publication and played-time LRU. */
public final class TemporaryRecommendationAudio {
    public interface Fetch {
        File download(File directory) throws Exception;
    }
    public interface Transfer {
        File download(File directory, IntConsumer progress) throws Exception;
    }
    public interface Publication {
        void publish(File audio) throws Exception;
    }

    public static final class FullException extends IOException {
        public FullException() { super("All temporary recommendation slots are in use."); }
    }

    private static final int CAPACITY = 20;
    private final File directory;
    private final int capacity;
    private final LongSupplier clock;
    private final Map<String, Entry> entries = new HashMap<>();
    private boolean loaded;

    public TemporaryRecommendationAudio(File directory) {
        this(directory, CAPACITY, System::currentTimeMillis);
    }

    TemporaryRecommendationAudio(File directory, int capacity, LongSupplier clock) {
        this.directory = directory;
        this.capacity = capacity;
        this.clock = clock;
    }

    synchronized boolean hasOtherConsumers(String key) {
        Entry entry = entries.get(key);
        return entry != null && entry.leases > 1;
    }

    /** Reuse one complete artifact or reserve one slot before fetching; concurrent callers join the same fetch. */
    public Lease acquire(String key, Fetch fetch) throws Exception {
        return acquire(key, (directory, progress) -> fetch.download(directory), ignored -> {});
    }

    /** Join shared progress and reacquire if only the producer was cancelled, preserving surviving add consumers. */
    public Lease acquire(String key, Transfer transfer, IntConsumer progress) throws Exception {
        return acquire(key, transfer, progress, () -> {});
    }

    /** Detach a cancelled waiting consumer promptly without cancelling a producer needed by another consumer. */
    public Lease acquire(String key, Transfer transfer, IntConsumer progress,
                         SongRetryHandler.Cancellation stop) throws Exception {
        if (!key.matches("[A-Za-z0-9_-]+")) throw new IllegalArgumentException("Invalid temporary audio identity.");
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            stop.check();
            Subscription subscription = new Subscription(progress);
            Reservation reserved = reserve(key, subscription);
            Entry entry = reserved.entry();
            subscription.update(reserved.version(), reserved.percent());
            try {
                if (reserved.producer()) complete(entry, transfer);
                while (true) {
                    stop.check();
                    try {
                        return new Lease(entry, entry.ready.get(100, TimeUnit.MILLISECONDS), subscription);
                    } catch (TimeoutException pending) {
                        // Poll only this consumer's cancellation while leaving the shared producer intact.
                    }
                }
            } catch (Exception failure) {
                release(entry, subscription);
                if (failure instanceof ExecutionException wrapped && wrapped.getCause() instanceof Exception cause) {
                    if (cause instanceof InterruptedException && !Thread.currentThread().isInterrupted()) continue;
                    throw cause;
                }
                throw failure;
            }
        }
    }

    private synchronized Reservation reserve(String key, Subscription subscription) throws IOException {
        load();
        Entry entry = entries.get(key);
        boolean producer = false;
        if (entry != null && entry.ready.isDone() && !valid(entry)) {
            if (entry.leases != 0) throw new IOException("Temporary audio is unavailable while in use.");
            remove(entry);
            entry = null;
        }
        if (entry == null) {
            if (entries.size() >= capacity) evict();
            entry = new Entry(key, new File(directory, key));
            Files.createDirectories(entry.directory.toPath());
            entries.put(key, entry);
            producer = true;
        }
        entry.leases++;
        entry.subscriptions.add(subscription);
        return new Reservation(entry, producer, entry.progressVersion, entry.percent);
    }

    /** Fan out transfer updates outside the admission lock; subscriptions reject reordered or detached callbacks. */
    private void progress(Entry entry, int percent) {
        List<Subscription> subscriptions;
        long version;
        int bounded = Math.max(-1, Math.min(100, percent));
        synchronized (this) {
            if (entry.percent == bounded) return;
            entry.percent = bounded;
            version = ++entry.progressVersion;
            subscriptions = List.copyOf(entry.subscriptions);
        }
        for (Subscription subscription : subscriptions) subscription.update(version, bounded);
    }

    private record Reservation(Entry entry, boolean producer, long version, int percent) {}

    private static final class Subscription {
        private final IntConsumer observer;
        private long version = -1;
        private boolean closed;

        Subscription(IntConsumer observer) { this.observer = observer; }

        synchronized void update(long currentVersion, int percent) {
            if (closed || currentVersion <= version) return;
            version = currentVersion;
            try { observer.accept(percent); }
            catch (RuntimeException ignored) { /* Progress must not fail the shared transfer. */ }
        }

        synchronized void close() { closed = true; }
    }

    /** Validate and atomically mark a completed download; incomplete files are never replayed or published. */
    private void complete(Entry entry, Transfer transfer) throws Exception {
        try {
            File audio = transfer.download(entry.directory, percent -> progress(entry, percent)).getCanonicalFile();
            if (!audio.getParentFile().equals(entry.directory.getCanonicalFile()) || audio.length() <= 0) {
                throw new IOException("The temporary recording is incomplete.");
            }
            Properties metadata = new Properties();
            metadata.setProperty("audio", audio.getName());
            metadata.setProperty("bytes", Long.toString(audio.length()));
            File staging = new File(entry.directory, ".ready-writing");
            try (var output = Files.newOutputStream(staging.toPath())) { metadata.store(output, null); }
            Files.move(staging.toPath(), new File(entry.directory, ".ready").toPath(),
                    StandardCopyOption.REPLACE_EXISTING);
            synchronized (this) {
                entry.audio = audio;
                entry.bytes = audio.length();
            }
            progress(entry, 100);
            entry.ready.complete(audio);
        } catch (Exception failure) {
            synchronized (this) {
                entry.ready.completeExceptionally(failure);
                entries.remove(entry.key, entry);
                delete(entry.directory);
            }
            throw failure;
        }
    }

    /** Recover only complete private artifacts; interrupted staging is discarded before admission. */
    private void load() throws IOException {
        if (loaded) return;
        Files.createDirectories(directory.toPath());
        File[] children = directory.listFiles();
        if (children == null) throw new IOException("Temporary recommendation storage is unavailable.");
        for (File child : children) {
            if (!child.isDirectory()) continue;
            try {
                Properties metadata = new Properties();
                try (var input = Files.newInputStream(new File(child, ".ready").toPath())) { metadata.load(input); }
                Entry entry = new Entry(child.getName(), child);
                entry.audio = new File(child, metadata.getProperty("audio")).getCanonicalFile();
                entry.bytes = Long.parseLong(metadata.getProperty("bytes"));
                entry.played = new File(child, ".played").lastModified();
                if (!entry.audio.getParentFile().equals(child.getCanonicalFile()) || !valid(entry)) {
                    throw new IOException("Incomplete temporary recording.");
                }
                entry.ready.complete(entry.audio);
                entries.put(entry.key, entry);
            } catch (IOException | RuntimeException incomplete) {
                delete(child);
            }
        }
        loaded = true;
        while (entries.size() > capacity) evict();
    }

    private boolean valid(Entry entry) {
        return entry.audio != null && entry.bytes > 0 && entry.audio.isFile() && entry.audio.length() == entry.bytes;
    }

    /** Evict only an unleased complete temporary recording, ordered by when playback last actually began. */
    private void evict() throws IOException {
        Entry oldest = entries.values().stream().filter(entry -> entry.leases == 0 && entry.ready.isDone())
                .min(Comparator.comparingLong((Entry entry) -> entry.played).thenComparing(entry -> entry.key))
                .orElseThrow(FullException::new);
        remove(oldest);
    }

    private void remove(Entry entry) throws IOException {
        delete(entry.directory);
        entries.remove(entry.key, entry);
    }

    private void release(Entry entry, Subscription subscription) throws IOException {
        subscription.close();
        synchronized (this) {
            entry.subscriptions.remove(subscription);
            entry.leases--;
            if (entry.leases == 0 && entry.promoted) remove(entry);
        }
    }

    private static void delete(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        Files.deleteIfExists(file.toPath());
    }

    /** Protects a temporary artifact until playback/publication finishes; promotion is explicit after success only. */
    public final class Lease implements AutoCloseable {
        private final Entry entry;
        private final File audio;
        private final Subscription subscription;
        private boolean closed;

        private Lease(Entry entry, File audio, Subscription subscription) {
            this.entry = entry;
            this.audio = audio;
            this.subscription = subscription;
        }
        public File file() { return audio; }

        public void played() throws IOException {
            synchronized (TemporaryRecommendationAudio.this) {
                if (closed) return;
                entry.played = clock.getAsLong();
                File marker = new File(entry.directory, ".played");
                if (!marker.exists()) Files.createFile(marker.toPath());
                if (!marker.setLastModified(entry.played)) throw new IOException("Unable to record preview recency.");
            }
        }

        public void promoted() {
            synchronized (TemporaryRecommendationAudio.this) { entry.promoted = true; }
        }

        /** Keep temporary status on publication failure and release it only after the permanent operation succeeds. */
        public void publish(Publication publication) throws Exception {
            publication.publish(audio);
            promoted();
        }

        @Override public void close() throws IOException {
            synchronized (TemporaryRecommendationAudio.this) {
                if (closed) return;
                closed = true;
            }
            release(entry, subscription);
        }
    }

    private static final class Entry {
        final String key;
        final File directory;
        final CompletableFuture<File> ready = new CompletableFuture<>();
        final List<Subscription> subscriptions = new ArrayList<>();
        File audio;
        long bytes;
        long played;
        int leases;
        boolean promoted;
        int percent = -1;
        long progressVersion;

        Entry(String key, File directory) { this.key = key; this.directory = directory; }
    }
}
