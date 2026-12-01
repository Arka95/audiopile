package com.audiopile.app.importing;

import android.content.Context;

import com.audiopile.app.importing.providers.youtube.YouTubeLinks;
import com.yausername.ffmpeg.FFmpeg;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;
import com.yausername.youtubedl_android.YoutubeDLResponse;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import kotlin.Unit;

/** Lazily executes one owned yt-dlp process per operation and returns attributed, temporary MP3s. */
public final class YtDlpDownloader implements ImportWorkflow.Downloader, AutoCloseable {
    private static final String SOURCE_MARKER = "AUDIOPILE_SOURCE:";
    private static final String OUTPUT_MARKER = "AUDIOPILE_OUTPUT:";
    private static final int MAX_QUARANTINES = 10;
    private final Runtime runtime;
    private final File root;
    private final String processPrefix;
    private final SongRetryHandler.Cancellation cancellation;
    private final IntConsumer progress;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile String activeProcessId;
    private File attemptDirectory;
    private String attemptKey;
    private boolean attemptSucceeded;
    private volatile File invalidSource;

    public YtDlpDownloader(Context context, String runId,
                           SongRetryHandler.Cancellation cancellation, IntConsumer progress) {
        this(new NativeRuntime(context.getApplicationContext()),
                new File(context.getCacheDir(), "audiopile-import"), runId, cancellation, progress);
    }

    YtDlpDownloader(Runtime runtime, File parent, String runId,
                    SongRetryHandler.Cancellation cancellation, IntConsumer progress) {
        this.runtime = runtime;
        this.cancellation = cancellation;
        this.progress = progress;
        processPrefix = "audiopile-" + ImportIds.hash(runId).substring(0, 16)
                + "-" + UUID.randomUUID();
        root = new File(parent, processPrefix);
    }

    /** Return the stable release tag successfully verified by a requested import in this process.
     * The SDK also persists this tag; an empty value means no successful stable update check occurred.
     */
    public static String runtimeVersion() {
        return NativeRuntime.VERSION.current();
    }

    /** Owns independent per-song downloaders while sharing only initialized runtime/version state.
     * Cancelling a playlist stops every owned process without affecting another job.
     */
    public static final class Group implements ImportWorkflow.DownloaderFactory, AutoCloseable {
        private final File parent;
        private final String runId;
        private final SongRetryHandler.Cancellation cancellation;
        private final Set<YtDlpDownloader> children = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private final AtomicBoolean stopped = new AtomicBoolean();
        private final java.util.concurrent.atomic.AtomicInteger active = new java.util.concurrent.atomic.AtomicInteger();
        private final java.util.concurrent.atomic.AtomicInteger peak = new java.util.concurrent.atomic.AtomicInteger();
        private final Runtime runtime;

        public Group(Context context, String runId, SongRetryHandler.Cancellation cancellation) {
            this(new NativeRuntime(context.getApplicationContext()),
                    new File(context.getCacheDir(), "audiopile-import"), runId, cancellation);
        }

        Group(Runtime nativeRuntime, File parent, String runId, SongRetryHandler.Cancellation cancellation) {
            this.parent = parent;
            this.runId = runId;
            this.cancellation = cancellation;
            runtime = new Runtime() {
                public void initialize() throws Exception { nativeRuntime.initialize(); }
                public String execute(YoutubeDLRequest request, String processId, IntConsumer progress,
                        Consumer<String> lines) throws Exception {
                    peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                    try { return nativeRuntime.execute(request, processId, progress, lines); }
                    finally { active.decrementAndGet(); }
                }
                public void cancel(String processId) { nativeRuntime.cancel(processId); }
            };
        }

        @Override public ImportWorkflow.Downloader open(RemoteTrack track, IntConsumer percent) throws Exception {
            YtDlpDownloader child = child(cancellation, percent);
            return new ImportWorkflow.Downloader() {
                public String search(RemoteTrack item, int variant, Set<String> excluded) throws Exception {
                    return child.search(item, variant, excluded);
                }
                public File download(RemoteTrack item, String url, boolean fresh) throws Exception {
                    return child.download(item, url, fresh);
                }
                public boolean quarantineInvalidSource() throws Exception { return child.quarantineInvalidSource(); }
                public void close() throws Exception {
                    try { child.close(); } finally { children.remove(child); }
                }
            };
        }

        /** Extract playlist metadata with the job's shared runtime and owned cancellation lifecycle.
         * Metadata executions participate in the same native-process metrics as song operations.
         */
        public String readPlaylist(String url, SongRetryHandler.Cancellation stop) throws Exception {
            YtDlpDownloader child = child(() -> {
                cancellation.check();
                stop.check();
            }, ignored -> {});
            try (child) {
                return child.readPlaylist(url);
            } finally {
                children.remove(child);
            }
        }

        private YtDlpDownloader child(SongRetryHandler.Cancellation stop, IntConsumer percent)
                throws InterruptedException {
            stop.check();
            if (stopped.get()) throw new InterruptedException();
            YtDlpDownloader child = new YtDlpDownloader(runtime, parent, runId, stop, percent);
            children.add(child);
            if (stopped.get()) child.cancel();
            return child;
        }

        public int peakProcesses() { return peak.get(); }
        @Override public void cancel() {
            stopped.set(true);
            for (YtDlpDownloader child : children) child.cancel();
        }
        @Override public void close() throws Exception {
            cancel();
            for (YtDlpDownloader child : children) {
                try { child.close(); } finally { children.remove(child); }
            }
        }
    }

    /** Read a full exposed playlist as flat JSON without downloading or converting audio.
     * The common execution boundary retains lazy initialization and owned-process cancellation.
     */
    public synchronized String readPlaylist(String url) throws Exception {
        check();
        YoutubeDLRequest request = baseRequest(YouTubeLinks.canonical(url));
        request.addOption("--flat-playlist");
        request.addOption("--dump-single-json");
        request.addOption("--skip-download");
        request.addOption("--yes-playlist");
        request.addOption("--ignore-errors");
        return execute(request, ignored -> {});
    }

    /** Resolve exactly one Python-compatible query variant, normalizing exclusions before ranking.
     * Only the workflow retries; fallback searches inspect at most five candidate recordings.
     */
    @Override
    public synchronized String search(RemoteTrack track, int variant, Set<String> excluded) throws Exception {
        check();
        if (track.title().isBlank()) {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "A song title is required.");
        }
        Set<String> normalized = new HashSet<>();
        for (String url : excluded) normalized.add(canonicalVideo(url));
        if (variant == 0 && !track.songUrl().isBlank()) {
            try {
                String direct = canonicalVideo(track.songUrl());
                if (!normalized.contains(direct)) return direct;
            } catch (IllegalArgumentException notDirectAudio) {
                // Other providers' song pages still use the ordinary metadata-based search.
            }
        }
        YoutubeDLRequest request = baseRequest("ytsearch" + (variant > 0 ? 5 : 1)
                + ":" + AudioMatching.query(track, variant));
        request.addOption("--flat-playlist");
        request.addOption("--dump-single-json");
        request.addOption("--skip-download");
        String output = execute(request, ignored -> {});
        try {
            JSONArray entries = new JSONObject(output).optJSONArray("entries");
            List<AudioCandidate> candidates = new ArrayList<>();
            if (entries != null) {
                for (int index = 0; index < entries.length(); index++) {
                    JSONObject entry = entries.optJSONObject(index);
                    if (entry == null) {
                        continue;
                    }
                    String raw = text(entry, "webpage_url");
                    if (raw.isBlank()) {
                        raw = text(entry, "url");
                    }
                    if (raw.isBlank()) {
                        raw = text(entry, "id");
                    }
                    try {
                        candidates.add(new AudioCandidate(canonicalVideo(raw), text(entry, "title"),
                                text(entry, "channel").isBlank() ? text(entry, "uploader")
                                        : text(entry, "channel"),
                                entry.optLong("duration", 0), text(entry, "availability")));
                    } catch (IllegalArgumentException ignored) {
                        // Malformed/non-video search entries are not usable fallback candidates.
                    }
                }
            }
            AudioCandidate found = AudioMatching.choose(track, candidates, variant, normalized);
            if (found != null) {
                return found.url();
            }
        } catch (org.json.JSONException exception) {
            throw new ImportFailure(ImportFailure.Code.SOURCE_UNAVAILABLE, -1,
                    "The video search response was invalid.");
        }
        throw new ImportFailure(ImportFailure.Code.NO_MATCH, -1, "No matching recording was found.");
    }

    /** Download/convert once into a unique owned directory, then replace tags with source attribution.
     * The returned file remains valid until the next download or close; library publication must copy it.
     */
    @Override
    public synchronized File download(RemoteTrack track, String url, boolean fresh) throws Exception {
        check();
        String canonical = canonicalVideo(url);
        String key = canonical + "\n" + ImportIds.metadataSignature(track);
        if (attemptDirectory == null || fresh || attemptSucceeded || !key.equals(attemptKey)) {
            clearAttempt();
            Files.createDirectories(root.toPath());
            attemptDirectory = Files.createTempDirectory(root.toPath(), "audio-").toFile();
            attemptKey = key;
        }
        invalidSource = null;
        YoutubeDLRequest request = downloadRequest(track, canonical, attemptDirectory, fresh);
        File[] source = {null};
        File[] output = {null};
        Consumer<String> line = value -> {
            File sourcePath = markerPath(value, SOURCE_MARKER);
            File outputPath = markerPath(value, OUTPUT_MARKER);
            if (sourcePath != null) {
                source[0] = sourcePath;
            }
            if (outputPath != null) {
                output[0] = outputPath;
            }
        };
        try {
            String stdout = execute(request, line);
            for (String value : stdout.split("\\R")) {
                line.accept(value);
            }
            check();
            File file = output[0];
            if (file == null || !ownedFile(file) || !file.getName().endsWith(".mp3")
                    || file.length() < 10) {
                throw new ImportFailure(ImportFailure.Code.INVALID_SOURCE, -1,
                        "The converted MP3 could not be verified.");
            }
            Mp3Metadata.write(file, track, canonical);
            check();
            attemptSucceeded = true;
            notifyProgress(100);
            return file;
        } catch (InterruptedException exception) {
            throw exception;
        } catch (Exception exception) {
            ImportFailure failure = ImportFailure.classify(exception);
            if (failure.code() == ImportFailure.Code.INVALID_SOURCE && ownedFile(source[0])) {
                invalidSource = source[0];
            }
            throw failure;
        }
    }

    /** Move only the exact invalid source reported by this attempt, never guessed siblings or library files.
     * Quarantined bytes use an undiscoverable suffix; close retains at most ten for this owner.
     */
    @Override
    public synchronized boolean quarantineInvalidSource() throws Exception {
        check();
        File source = invalidSource;
        if (!ownedFile(source)) {
            return false;
        }
        Path quarantine = root.toPath().resolve(".quarantine");
        Files.createDirectories(quarantine);
        Path target = quarantine.resolve(UUID.randomUUID() + ".invalid");
        Files.move(source.toPath(), target);
        invalidSource = null;
        return true;
    }

    /** Signal cancellation without taking the operation lock; only this instance's current ID is destroyed.
     * The execution monitor repeats cancellation to cover process-registration races in the native wrapper.
     */
    public void cancel() {
        cancelled.set(true);
        String id = activeProcessId;
        if (id != null) {
            runtime.cancel(id);
        }
    }

    /** Cancel before waiting for an active operation, then remove only owned working files.
     * Retain only ten quarantines in this completed owner's directory, never prune another active run.
     */
    @Override
    public void close() throws IOException {
        closed.set(true);
        cancel();
        synchronized (this) {
            clearAttempt();
            pruneQuarantines();
            if (root.isDirectory()) {
                String[] children = root.list();
                if (children != null && children.length == 0) {
                    Files.deleteIfExists(root.toPath());
                }
            }
        }
    }

    private void pruneQuarantines() throws IOException {
        File directory = new File(root, ".quarantine");
        File[] files = directory.listFiles(file -> file.getName().matches(
                "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.invalid")
                && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS));
        if (files == null) {
            return;
        }
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed()
                .thenComparing(File::getName));
        for (int index = MAX_QUARANTINES; index < files.length; index++) {
            Files.deleteIfExists(files[index].toPath());
        }
    }

    private void check() throws InterruptedException {
        if (cancelled.get() || closed.get() || Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("Import cancelled.");
        }
        cancellation.check();
    }

    private String execute(YoutubeDLRequest request, Consumer<String> lines) throws Exception {
        check();
        runtime.initialize();
        check();
        String id = processPrefix + "-" + UUID.randomUUID();
        AtomicBoolean finished = new AtomicBoolean();
        activeProcessId = id;
        Thread monitor = new Thread(() -> monitor(id, finished), "audiopile-cancellation");
        monitor.setDaemon(true);
        monitor.start();
        try {
            check();
            String result = runtime.execute(request, id, this::notifyProgress, lines);
            check();
            return result;
        } catch (YoutubeDL.CanceledException exception) {
            throw new InterruptedException("Import cancelled.");
        } catch (InterruptedException exception) {
            runtime.cancel(id);
            throw exception;
        } catch (Exception exception) {
            check();
            throw ImportFailure.classify(exception);
        } finally {
            finished.set(true);
            monitor.interrupt();
            activeProcessId = null;
        }
    }

    private void monitor(String id, AtomicBoolean finished) {
        while (!finished.get()) {
            try {
                if (cancelled.get() || closed.get()) {
                    runtime.cancel(id);
                } else {
                    cancellation.check();
                }
                Thread.sleep(150);
            } catch (InterruptedException exception) {
                if (finished.get()) {
                    return;
                }
                cancelled.set(true);
                runtime.cancel(id);
            }
        }
    }

    private void notifyProgress(int value) {
        try {
            progress.accept(Math.max(0, Math.min(100, value)));
        } catch (RuntimeException ignored) {
            // Progress reporting cannot invalidate successfully converted audio.
        }
    }

    private File markerPath(String line, String marker) {
        if (!line.startsWith(marker)) {
            return null;
        }
        try {
            Object value = new JSONTokener(line.substring(marker.length())).nextValue();
            if (!(value instanceof String path)) {
                return null;
            }
            File file = new File(path);
            return ownedPath(file) ? file.getCanonicalFile() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean ownedPath(File file) throws IOException {
        return file != null && attemptDirectory != null
                && file.getCanonicalFile().getParentFile().equals(attemptDirectory.getCanonicalFile())
                && !Files.isSymbolicLink(file.toPath());
    }

    private boolean ownedFile(File file) throws IOException {
        return ownedPath(file) && Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    private void clearAttempt() throws IOException {
        invalidSource = null;
        if (attemptDirectory == null) {
            return;
        }
        Files.walkFileTree(attemptDirectory.toPath(), new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path directory, IOException exception) throws IOException {
                if (exception != null) {
                    throw exception;
                }
                Files.delete(directory);
                return FileVisitResult.CONTINUE;
            }
        });
        attemptDirectory = null;
        attemptKey = null;
        attemptSucceeded = false;
    }

    static YoutubeDLRequest downloadRequest(RemoteTrack track, String url, File directory, boolean fresh) {
        String suffix = track.title().isEmpty() && track.artist().isEmpty()
                && track.album().isEmpty() && track.songId().isEmpty()
                ? "" : " [" + ImportIds.metadataSignature(track) + "]";
        YoutubeDLRequest request = baseRequest(url);
        request.addOption("--format", "bestaudio[ext=m4a]/bestaudio");
        request.addOption("--output", new File(directory,
                "%(title)s [%(id)s]" + suffix + ".%(ext)s").getAbsolutePath());
        request.addOption("--windows-filenames");
        request.addOption("--no-playlist");
        request.addOption("--no-overwrites");
        request.addOption("--extract-audio");
        request.addOption("--audio-format", "mp3");
        request.addOption("--audio-quality", "192K");
        request.addOption("--no-simulate");
        request.addOption("--newline");
        request.addOption("--progress");
        request.addOption(fresh ? "--no-continue" : "--continue");
        request.addOption("--print", "before_dl:" + SOURCE_MARKER + "%(filename)j");
        request.addOption("--print", "after_move:" + OUTPUT_MARKER + "%(filepath)j");
        return request;
    }

    private static YoutubeDLRequest baseRequest(String input) {
        YoutubeDLRequest request = new YoutubeDLRequest(input);
        request.addOption("--ignore-config");
        request.addOption("--no-cache-dir");
        request.addOption("--socket-timeout", 20);
        request.addOption("--retries", 0);
        request.addOption("--fragment-retries", 0);
        request.addOption("--extractor-retries", 0);
        request.addOption("--file-access-retries", 0);
        request.addOption("--no-warnings");
        return request;
    }

    static String canonicalVideo(String value) {
        String id = value.strip();
        if (!id.matches("[A-Za-z0-9_-]{11}")) {
            URI uri = URI.create(id);
            if (!"https".equals(uri.getScheme()) || uri.getRawUserInfo() != null || uri.getPort() != -1) {
                throw new IllegalArgumentException("Use an HTTPS YouTube video link.");
            }
            if ("youtu.be".equals(uri.getHost())) {
                id = uri.getPath().substring(1);
            } else if (Set.of("youtube.com", "www.youtube.com", "music.youtube.com", "m.youtube.com")
                    .contains(String.valueOf(uri.getHost())) && "/watch".equals(uri.getPath())) {
                id = "";
                for (String part : String.valueOf(uri.getRawQuery()).split("&")) {
                    String[] pair = part.split("=", 2);
                    if (pair.length == 2 && pair[0].equals("v")) {
                        try {
                            id = URLDecoder.decode(pair[1], StandardCharsets.UTF_8.name());
                        } catch (java.io.UnsupportedEncodingException impossible) {
                            throw new IllegalStateException(impossible);
                        }
                        break;
                    }
                }
            } else {
                throw new IllegalArgumentException("Use a single YouTube video link.");
            }
        }
        if (!id.matches("[A-Za-z0-9_-]{11}")) {
            throw new IllegalArgumentException("The YouTube video identifier is invalid.");
        }
        return "https://www.youtube.com/watch?v=" + id;
    }

    private static String text(JSONObject object, String key) {
        return object.isNull(key) ? "" : object.optString(key, "");
    }

    /** Injectable native boundary keeps functional tests offline without loading Python or FFmpeg. */
    interface Runtime {
        void initialize() throws Exception;
        String execute(YoutubeDLRequest request, String processId, IntConsumer progress,
                       Consumer<String> lines) throws Exception;
        void cancel(String processId);
    }

    /** Shares only successfully verified stable versions across import jobs in this process. */
    static final class StableVersion {
        private String version = "";

        synchronized String require(SongRetryHandler.Operation<String> updater) throws Exception {
            if (!version.isEmpty()) {
                return version;
            }
            String updated = updater.run();
            if (updated == null || !updated.matches("[A-Za-z0-9._+-]{1,100}")) {
                throw new IOException("The stable release tag could not be verified.");
            }
            version = updated;
            return version;
        }

        synchronized String current() {
            return version;
        }
    }

    /** Suppresses nested update attempts for one job without poisoning later jobs or explicit retries. */
    static final class JobUpdate {
        private final StableVersion version;
        private ImportFailure failure;

        JobUpdate(StableVersion version) {
            this.version = version;
        }

        synchronized String require(SongRetryHandler.Operation<String> updater) throws Exception {
            String verified = version.current();
            if (!verified.isEmpty()) {
                return verified;
            }
            if (failure != null) {
                throw failure;
            }
            try {
                return version.require(updater);
            } catch (InterruptedException exception) {
                throw exception;
            } catch (Exception exception) {
                failure = new ImportFailure(ImportFailure.Code.SOURCE_UNAVAILABLE, -1,
                        "The current stable yt-dlp release could not be verified.");
                throw failure;
            }
        }
    }

    /** Adapts Maven 0.18.1 APIs, checking current stable yt-dlp only when an import first needs it. */
    private static final class NativeRuntime implements Runtime {
        private static final StableVersion VERSION = new StableVersion();
        private final Context context;
        private final JobUpdate update = new JobUpdate(VERSION);
        private boolean initialized;

        private NativeRuntime(Context context) {
            this.context = context;
        }

        @Override
        public synchronized void initialize() throws Exception {
            if (initialized) return;
            YoutubeDL.getInstance().init(context);
            FFmpeg.getInstance().init(context);
            update.require(() -> {
                YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE);
                return YoutubeDL.getInstance().version(context);
            });
            initialized = true;
        }

        @Override
        public String execute(YoutubeDLRequest request, String processId, IntConsumer progress,
                              Consumer<String> lines) throws Exception {
            YoutubeDLResponse response = YoutubeDL.getInstance().execute(request, processId,
                    (percent, eta, line) -> {
                        if (line != null) {
                            lines.accept(line);
                        }
                        if (Float.isFinite(percent) && percent >= 0) {
                            try {
                                progress.accept(Math.max(0, Math.min(99, percent.intValue())));
                            } catch (RuntimeException ignored) {
                                // Observers cannot abort native stream drainage.
                            }
                        }
                        return Unit.INSTANCE;
                    });
            if (response.getExitCode() != 0) {
                ImportFailure failure = ImportFailure.classify(new Exception(response.getErr()));
                throw new ImportFailure(failure.code(), response.getExitCode(),
                        "The media process failed: " + failure.code().value() + ".");
            }
            return response.getOut();
        }

        @Override
        public synchronized void cancel(String processId) {
            try {
                YoutubeDL.getInstance().destroyProcessById(processId);
            } catch (RuntimeException ignored) {
                // Native process completion can race the wrapper's map lookup; the monitor repeats.
            }
        }
    }
}
