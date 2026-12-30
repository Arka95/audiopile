package com.audiopile.core.downloader;

import com.audiopile.core.image.CoverArtResizer;
import com.audiopile.core.importing.AudioMatcher;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.AudioCandidate;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntConsumer;
/** Runs Java extraction and direct audio transfer inside owned per-track scopes, without conversion. */
public final class YouTubeAudioDownloader implements IAudioDownloader {
    public interface IExtractor {
        List<AudioCandidate> search(String query, ICancellation stop) throws Exception;
        List<AudioFormat.Stream> streams(String url, ICancellation stop) throws Exception;
        ProviderPlaylist playlist(PlaylistLink playlist, ICancellation stop) throws Exception;
    }
    interface IContainerPreparer {
        void prepare(File file, AudioFormat format, ICancellation stop) throws Exception;
    }
    private final Group group;
    private final ICancellation cancellation;
    private final IntConsumer progress;
    private final File root;
    private final HttpAudioDownloader transfer;
    private final CoverArtLoader coverArt;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Object lifecycle = new Object();
    private Thread operation;
    private String sourceKey = "";
    private AudioFormat.Stream selected;
    private File output;
    private boolean completed;
    private File invalid;

    private YouTubeAudioDownloader(Group group, ICancellation cancellation, IntConsumer progress) {
        this.group = group;
        this.cancellation = cancellation;
        this.progress = progress;
        root = new File(group.parent, "audiopile-" + StableIds.hash(group.runId).substring(0, 16) + "-" + UUID.randomUUID());
        transfer = new HttpAudioDownloader(group.connections, this::check);
        coverArt = new CoverArtLoader(group.connections, group.images, group.coverArtCache, this::check);
    }

    /** Owns job-scoped downloads/settings while the Java SDK shares only stateless HTTP configuration.
     * Cancellation affects this group's extraction threads and media connections, never another job.
     */
    public static final class Group implements IAudioDownloaderFactory, AutoCloseable {
        private final File parent;
        private final String runId;
        private final AudioSettings settings;
        private final IExtractor extractor;
        private final ICancellation stop;
        private final HttpAudioDownloader.IConnections connections;
        private final IContainerPreparer containers;
        private final CoverArtLoader.INormalizer images;
        private final CoverArtLoader.Cache coverArtCache;
        private final Set<YouTubeAudioDownloader> children = ConcurrentHashMap.newKeySet();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicInteger active = new AtomicInteger();
        private final AtomicInteger peak = new AtomicInteger();
        private final ImportMetrics metrics;

        public Group(File parent, String runId, AudioSettings settings, ICancellation stop) {
            this(parent, runId, settings, stop, new NewPipeClient(),
                    url -> (java.net.HttpURLConnection) java.net.URI.create(url).toURL().openConnection(),
                    M4aRepackager::prepare);
        }

        public Group(File parent, String runId, AudioSettings settings, ICancellation stop,
                     ImportMetrics metrics) {
            this(parent, runId, settings, stop, new NewPipeClient(),
                    url -> (java.net.HttpURLConnection) java.net.URI.create(url).toURL().openConnection(),
                    M4aRepackager::prepare, CoverArtResizer::normalize, metrics);
        }

        private <T> T measure(String stage, ImportMetrics.IOperation<T> operation) throws Exception {
            return metrics == null ? operation.run() : metrics.measure(stage, operation);
        }

        Group(File parent, String runId, AudioSettings settings, ICancellation stop,
                IExtractor extractor, HttpAudioDownloader.IConnections connections, IContainerPreparer containers) {
            this(parent, runId, settings, stop, extractor, connections, containers, CoverArtResizer::normalize);
        }

        Group(File parent, String runId, AudioSettings settings, ICancellation stop,
                IExtractor extractor, HttpAudioDownloader.IConnections connections, IContainerPreparer containers,
                CoverArtLoader.INormalizer images) {
            this(parent, runId, settings, stop, extractor, connections, containers, images, null);
        }

        Group(File parent, String runId, AudioSettings settings, ICancellation stop,
                IExtractor extractor, HttpAudioDownloader.IConnections connections, IContainerPreparer containers,
                CoverArtLoader.INormalizer images, ImportMetrics metrics) {
            this.parent = parent;
            this.runId = runId;
            this.settings = settings;
            this.stop = stop;
            this.extractor = extractor;
            this.connections = connections;
            this.containers = containers;
            this.images = images;
            this.coverArtCache = new CoverArtLoader.Cache(parent);
            this.metrics = metrics;
        }

        private YouTubeAudioDownloader child(ICancellation stop, IntConsumer progress)
                throws InterruptedException {
            stop.check();
            if (cancelled.get()) throw new InterruptedException();
            YouTubeAudioDownloader child = new YouTubeAudioDownloader(this, stop, progress);
            children.add(child);
            if (cancelled.get()) child.cancel();
            return child;
        }

        @Override public IAudioDownloader open(ProviderTrack track, IntConsumer progress) throws Exception {
            return child(stop, progress);
        }

        public ProviderPlaylist readPlaylist(PlaylistLink playlist, ICancellation cancellation) throws Exception {
            try (YouTubeAudioDownloader child = child(() -> { stop.check(); cancellation.check(); }, ignored -> {})) {
                return child.run(() -> {
                    try {
                        return extractor.playlist(playlist, child::check);
                    } catch (Exception error) {
                        if (NewPipeClient.isPlaylistParserFailure(error)) {
                            throw ImportFailure.sourceFormatChanged("The YouTube playlist data could not be parsed.");
                        }
                        throw error;
                    }
                });
            }
        }

        public int peakOperations() { return peak.get(); }
        @Override public void cancel() {
            cancelled.set(true);
            for (YouTubeAudioDownloader child : children) child.cancel();
        }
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

    /** Prefer a valid original watch URL, then use the existing bounded metadata matcher on retries.
     * Candidate exclusions and ranking retain the same source identity and retry behavior.
     */
    @Override public synchronized String search(ProviderTrack track, int variant, Set<String> excluded) throws Exception {
        return run(() -> {
            if (track.title().isBlank()) {
                throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "A track title is required.");
            }
            Set<String> normalized = new HashSet<>();
            for (String url : excluded) normalized.add(YouTubeLinks.canonicalVideo(url));
            if (variant == 0 && !track.trackUrl().isBlank()) {
                try {
                    String direct = YouTubeLinks.canonicalVideo(track.trackUrl());
                    if (!normalized.contains(direct)) return direct;
                } catch (IllegalArgumentException notVideo) {
                    // Other providers' track pages require metadata-based YouTube matching.
                }
            }
            List<AudioCandidate> candidates = group.measure("source_search",
                    () -> group.extractor.search(AudioMatcher.query(track, variant), this::check));
            if (variant == 0 && candidates.size() > 1) candidates = candidates.subList(0, 1);
            AudioCandidate found = AudioMatcher.choose(track, candidates, variant, normalized);
            if (found == null) throw new ImportFailure(ImportFailure.Code.NO_MATCH, -1, "No matching recording was found.");
            return found.url();
        });
    }

    /** Save the selected original container, resume transient partial transfers and attach source tags.
     * Fresh attempts and completed outputs never replay media; library publication copies before close.
     */
    @Override public synchronized File download(ProviderTrack track, String url, boolean fresh) throws Exception {
        return run(() -> {
            String canonical = YouTubeLinks.canonicalVideo(url);
            String key = canonical + "\n" + StableIds.metadataSignature(track);
            if (fresh || completed || !sourceKey.equals(key)) {
                clearOutput();
                selected = null;
                sourceKey = key;
            }
            completed = false;
            invalid = null;
            if (selected == null) {
                List<AudioFormat.Stream> streams = group.measure("source_streams",
                        () -> group.extractor.streams(canonical, this::check));
                try { selected = group.settings.format().select(streams, group.settings.bitrateKbps()); }
                catch (IllegalArgumentException missing) {
                    throw ImportFailure.sourceUnavailable("The selected source audio format is unavailable.");
                }
            }
            Files.createDirectories(root.toPath());
            if (output == null) output = new File(root, filename(track, canonical, selected.format()));
            try {
                group.measure("audio_transfer", () -> {
                    transfer.download(selected.url(), output, !fresh, progress);
                    return null;
                });
                check();
                try {
                    group.measure("container_prepare", () -> {
                        group.containers.prepare(output, selected.format(), this::check);
                        return null;
                    });
                    tagOutput(track, canonical);
                }
                catch (AudioMetadata.InvalidAudioException malformed) {
                    throw new ImportFailure(ImportFailure.Code.INVALID_SOURCE, -1, "The source audio could not be verified.");
                }
                catch (Exception | Error afterPreparing) {
                    // The file may already be rewritten, so a retry must not resume it with a ranged download.
                    clearOutput();
                    selected = null;
                    throw afterPreparing;
                }
                completed = true;
                try { progress.accept(100); } catch (RuntimeException ignored) { /* Best-effort UI progress. */ }
                return output;
            } catch (ImportFailure error) {
                if (error.code() == ImportFailure.Code.INVALID_SOURCE) invalid = output;
                throw error;
            }
        });
    }

    private void tagOutput(ProviderTrack track, String canonical) throws Exception {
        byte[] coverArtBytes = coverArtEnabled() && selected.format() == AudioFormat.M4A
                ? group.measure("cover_art_load", () -> coverArt.load(track)) : null;
        group.measure("audio_tag", () -> {
            AudioMetadata.write(output, track, canonical, coverArtBytes);
            return null;
        });
    }

    /** Resolve normalized source cover art independently of media search or transfer.
     * Existing recordings use this same owned loader for metadata-only enrichment.
     */
    @Override public synchronized byte[] coverArt(ProviderTrack track) throws Exception {
        return coverArtEnabled() ? run(() -> group.measure("cover_art_load", () -> coverArt.load(track))) : null;
    }

    @Override public boolean coverArtEnabled() { return group.settings.downloadCoverArt(); }

    private static String filename(ProviderTrack track, String url, AudioFormat format) {
        String title = track.title().replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", "_").strip();
        if (title.length() > 140) title = title.substring(0, 140);
        if (title.isBlank()) title = "Audio";
        return title + " [" + url.substring(url.lastIndexOf('=') + 1) + "] ["
                + StableIds.metadataSignature(track) + "]." + format.extension();
    }

    @Override public synchronized boolean quarantineInvalidSource() throws Exception {
        check();
        if (invalid == null || !Files.isRegularFile(invalid.toPath(), LinkOption.NOFOLLOW_LINKS)) return false;
        File directory = new File(root, ".quarantine");
        Files.createDirectories(directory.toPath());
        Files.move(invalid.toPath(), new File(directory, UUID.randomUUID() + ".invalid").toPath());
        invalid = null;
        output = null;
        return true;
    }

    private synchronized <T> T run(DownloadRetryHandler.IOperation<T> task) throws Exception {
        synchronized (lifecycle) {
            check();
            operation = Thread.currentThread();
        }
        group.peak.accumulateAndGet(group.active.incrementAndGet(), Math::max);
        try {
            T value = task.run();
            check();
            return value;
        } catch (InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception error) {
            check();
            if (error instanceof ImportFailure failure) throw failure;
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof ImportFailure failure) throw failure;
                String type = cause.getClass().getSimpleName();
                if (type.equals("ReCaptchaException")) {
                    throw new ImportFailure(ImportFailure.Code.RATE_LIMITED, -1, "YouTube requires verification.");
                }
                if (type.equals("AgeRestrictedContentException")) {
                    throw new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, -1, "The recording requires sign-in.");
                }
            }
            throw ImportFailure.classify(error);
        } finally {
            group.active.decrementAndGet();
            synchronized (lifecycle) { operation = null; }
        }
    }

    private void check() throws InterruptedException {
        if (cancelled.get() || group.cancelled.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        cancellation.check();
    }

    private void cancel() {
        cancelled.set(true);
        transfer.close();
        coverArt.close();
        synchronized (lifecycle) { if (operation != null) operation.interrupt(); }
    }

    private void clearOutput() throws IOException {
        if (output != null) Files.deleteIfExists(output.toPath());
        output = null;
    }

    @Override public void close() throws IOException {
        cancel();
        synchronized (this) {
            try {
                clearOutput();
                File directory = new File(root, ".quarantine");
                File[] retained = directory.listFiles(file -> file.getName().endsWith(".invalid")
                        && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS));
                if (retained != null) {
                    java.util.Arrays.sort(retained, Comparator.comparingLong(File::lastModified).reversed());
                    for (int index = 10; index < retained.length; index++) Files.deleteIfExists(retained[index].toPath());
                }
                String[] children = root.list();
                if (children != null && children.length == 0) Files.deleteIfExists(root.toPath());
            } finally {
                group.children.remove(this);
            }
        }
    }
}
