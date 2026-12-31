package com.audiopile.core.downloader;

import com.audiopile.core.importing.AudioMatcher;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.AudioCandidate;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
/**
 * Runs Java extraction and direct Audio transfer inside owned per-Track scopes, without conversion.
 * Instances are opened and tracked by {@link YouTubeAudioDownloaderFactory}. One instance serves one Track at a time:
 * it keeps the chosen source stream and the partial output file across retries so transient failures resume, owns a
 * private work directory under the factory's parent, and can be cancelled from another thread.
 */
public final class YouTubeAudioDownloader implements IAudioDownloader {
    /** Source lookup port: the replaceable boundary to the YouTube extraction library. */
    public interface IExtractor {
        /** Return a bounded list of candidate videos for a metadata query, each with a canonical watch URL. */
        List<AudioCandidate> search(String query, ICancellation stop) throws Exception;
        /** Return the directly downloadable Audio-only streams of a canonical video URL and the album it names. */
        AudioSource source(String url, ICancellation stop) throws Exception;
        /** Read the playlist identity, name and Track entries (following continuation pages) for a validated playlist link. */
        ProviderPlaylist playlist(PlaylistLink playlist, ICancellation stop) throws Exception;
        /** Read the Track data (name, uploader, duration, thumbnail) of one canonical video URL. */
        ProviderTrack audio(String url, ICancellation stop) throws Exception;
    }
    /** What one video offers: its Audio-only streams and the album of official audio, empty for other videos. */
    public record AudioSource(List<AudioFormat.Stream> streams, String album) {}
    /** Post-transfer container step (for example repackaging fragmented M4A) applied to the downloaded file in place. */
    interface IContainerPreparer {
        void prepare(File file, AudioFormat format, ICancellation stop) throws Exception;
    }
    private final YouTubeAudioDownloaderFactory factory;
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
    /** Album named by the video that {@link #selected} belongs to. */
    private String sourceAlbum = "";
    private File output;
    private boolean completed;
    private File invalid;

    /**
     * Create the unique work directory path (run hash plus random suffix, created lazily on first download) and the owned
     * HTTP and CoverArt helpers, all of which cancel through {@link #check()}. The CoverArt cache is shared per job.
     */
    YouTubeAudioDownloader(YouTubeAudioDownloaderFactory factory, ICancellation cancellation, IntConsumer progress) {
        this.factory = factory;
        this.cancellation = cancellation;
        this.progress = progress;
        root = new File(factory.workDirectory(),
                "audiopile-" + StableIds.hash(factory.runId()).substring(0, 16) + "-" + UUID.randomUUID());
        transfer = new HttpAudioDownloader(factory.engines().connections(), this::check);
        coverArt = new CoverArtLoader(factory.engines().connections(), factory.engines().images(),
                factory.coverArtCache(), this::check, factory::measure);
    }

    /** Read a playlist through the shared extractor, mapping parser failures to a source-format failure. */
    ProviderPlaylist readPlaylist(PlaylistLink playlist) throws Exception {
        return read(() -> factory.engines().extractor().playlist(playlist, this::check));
    }

    /** Read one video's Track data through the shared extractor, with the same failure mapping as a playlist. */
    ProviderTrack readAudio(String url) throws Exception {
        return read(() -> factory.engines().extractor().audio(url, this::check));
    }

    /** Run a metadata read in this downloader's scope and report data that could not be parsed as a source-format failure. */
    private <T> T read(java.util.concurrent.Callable<T> metadata) throws Exception {
        return run(() -> {
            try {
                return metadata.call();
            } catch (Exception error) {
                if (NewPipeClient.isPlaylistParserFailure(error)) {
                    throw ImportFailure.sourceFormatChanged("The YouTube data could not be parsed.");
                }
                throw error;
            }
        });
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
            List<AudioCandidate> candidates = factory.measure("source_search",
                    () -> factory.engines().extractor().search(AudioMatcher.query(track, variant), this::check));
            if (variant == 0 && candidates.size() > 1) candidates = candidates.subList(0, 1);
            AudioCandidate found = AudioMatcher.choose(track, candidates, variant, normalized);
            if (found == null) throw new ImportFailure(ImportFailure.Code.NO_MATCH, -1, "No matching audio was found.");
            return found.url();
        });
    }

    /**
     * Save the selected original container, resume transient partial transfers and attach source tags.
     * Steps run in order: stream selection, ranged transfer, container preparation, then tagging (CoverArt for M4A only).
     * A fresh attempt, a completed output or a changed source/Track signature discards the old file; a failure after
     * preparation also discards it because the file may already be rewritten and cannot be resumed with a range request.
     * Library publication copies the file before close.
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
                AudioSource source = factory.measure("source_streams",
                        () -> factory.engines().extractor().source(canonical, this::check));
                sourceAlbum = source.album();
                try { selected = factory.settings().format().select(source.streams(), factory.settings().bitrateKbps()); }
                catch (IllegalArgumentException missing) {
                    throw ImportFailure.sourceUnavailable("The selected source audio format is unavailable.");
                }
            }
            Files.createDirectories(root.toPath());
            if (output == null) output = new File(root, filename(track, canonical, selected.format()));
            try {
                factory.measure("audio_transfer", () -> {
                    transfer.download(selected.url(), output, !fresh, progress);
                    return null;
                });
                check();
                try {
                    factory.measure("container_prepare", () -> {
                        factory.engines().containers().prepare(output, selected.format(), this::check);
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
                if (error.code() == ImportFailure.Code.ACCESS_DENIED) {
                    // The refused stream link is unusable, so the next attempt extracts a new one for the same video.
                    clearOutput();
                    selected = null;
                }
                throw error;
            }
        });
    }

    /**
     * Embed the Track's tags (and normalized CoverArt, loaded only for M4A when enabled) into the downloaded file in place.
     * A Track without an album gets the one its video names.
     */
    private void tagOutput(ProviderTrack track, String canonical) throws Exception {
        byte[] coverArtBytes = coverArtEnabled() && selected.format() == AudioFormat.M4A
                ? factory.measure("cover_art_load", () -> coverArt.load(track)) : null;
        ProviderTrack tagged = track.album().isBlank()
                ? track.withDetails(sourceAlbum, track.albumArtist(), track.genre()) : track;
        factory.measure("audio_tag", () -> {
            AudioMetadata.write(output, tagged, canonical, coverArtBytes);
            return null;
        });
    }

    /** Resolve normalized source cover art independently of media search or transfer.
     * Existing audio uses this same owned loader for metadata-only enrichment.
     */
    @Override public synchronized byte[] coverArt(ProviderTrack track) throws Exception {
        return coverArtEnabled() ? run(() -> factory.measure("cover_art_load", () -> coverArt.load(track))) : null;
    }

    @Override public boolean coverArtEnabled() { return factory.settings().downloadCoverArt(); }

    /**
     * Build a file name from the Track title (forbidden and control characters replaced by '_', cut to 140 chars), the video id
     * and the metadata signature, so different Tracks or sources never collide and the name is valid on every file system.
     */
    private static String filename(ProviderTrack track, String url, AudioFormat format) {
        String title = track.title().replaceAll("[<>:\"/\\\\|?*\\p{Cntrl}]", "_").strip();
        if (title.length() > 140) title = title.substring(0, 140);
        if (title.isBlank()) title = "Audio";
        return title + " [" + url.substring(url.lastIndexOf('=') + 1) + "] ["
                + StableIds.metadataSignature(track) + "]." + format.extension();
    }

    /**
     * Move the output flagged invalid into the work directory's .quarantine folder under a random name and forget it, so the
     * next attempt downloads fresh. Returns false when nothing was flagged or the file is not a regular file (symlinks are not followed).
     */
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

    /**
     * Run a task as this instance's single active operation: records the worker thread so {@link #cancel()} can interrupt it,
     * counts it for the factory's peak-concurrency tracking, and always checks cancellation afterwards. Failures are
     * normalized: ImportFailure passes through, verification and age-restriction errors found in the cause chain map to
     * specific codes, and anything else is classified.
     */
    private synchronized <T> T run(DownloadRetryHandler.IOperation<T> task) throws Exception {
        synchronized (lifecycle) {
            check();
            operation = Thread.currentThread();
        }
        factory.operationStarted();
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
                    throw new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, -1, "The audio requires sign-in.");
                }
            }
            throw ImportFailure.classify(error);
        } finally {
            factory.operationFinished();
            synchronized (lifecycle) { operation = null; }
        }
    }

    /** Throw InterruptedException when this downloader or its factory was cancelled or the thread interrupted, then defer to the job's check. */
    private void check() throws InterruptedException {
        if (cancelled.get() || factory.isCancelled() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException();
        }
        cancellation.check();
    }

    /**
     * Mark this downloader cancelled, close the HTTP and CoverArt helpers (disconnecting live connections) and interrupt the
     * running operation thread. Safe from any thread and idempotent; files are cleaned up later by {@link #close()}.
     */
    void cancel() {
        cancelled.set(true);
        transfer.close();
        coverArt.close();
        synchronized (lifecycle) { if (operation != null) operation.interrupt(); }
    }

    /** Delete the current output file if present and forget it, so the next attempt starts from byte zero. */
    private void clearOutput() throws IOException {
        if (output != null) Files.deleteIfExists(output.toPath());
        output = null;
    }

    /**
     * Cancel, delete the whole work directory with its partial output and quarantined files, and always unregister from
     * the factory even when cleanup throws. A finished download has already been copied to the library by then.
     */
    @Override public void close() throws IOException {
        cancel();
        synchronized (this) {
            try {
                output = null;
                WorkFolders.delete(root);
            } finally {
                factory.release(this);
            }
        }
    }
}
