package com.audiopile.app.importing;

import com.audiopile.app.importing.providers.youtube.YouTubePlaylistImporterTest;
import com.yausername.youtubedl_android.YoutubeDL;
import com.yausername.youtubedl_android.YoutubeDLRequest;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.Stream;

import static org.junit.Assert.*;

/** Functional downloader tests use fake process effects and project-owned files, never live downloads. */
public class YtDlpDownloaderTest {
    private static final RemoteTrack TRACK = new RemoteTrack(
            "AMAZON", "Song", "Artist", "Album", 1, 200, "");
    private static final String VIDEO = "https://www.youtube.com/watch?v=abcdefghijk";
    private Path directory;

    @Before
    public void prepare() throws IOException {
        Files.createDirectories(Path.of("build"));
        directory = Files.createTempDirectory(Path.of("build"), "adapter-test-");
    }

    @After
    public void cleanup() throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    public void lazySearchUsesFallbackRankingAndCanonicalExclusions() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        runtime.action = (request, progress, lines) -> {
            assertTrue(request.buildCommand().contains("ytsearch5:Song Artist official audio"));
            return """
                    {"entries":[
                      {"id":"abcdefghijk","title":"Song official audio","channel":"Artist - Topic","duration":200},
                      {"id":"lmnopqrstuv","title":"Song cover","channel":"Artist","duration":200},
                      {"id":"12345678901","title":"Song audio","channel":"Artist","duration":203},
                      {"id":"ABCDEFGHIJK","title":"Song audio","channel":"Artist","availability":"needs_auth"}
                    ]}
                    """;
        };
        try (YtDlpDownloader downloader = downloader(runtime)) {
            assertEquals(0, runtime.initializations);
            assertEquals("https://www.youtube.com/watch?v=12345678901",
                    downloader.search(TRACK, 1, Set.of("https://youtu.be/abcdefghijk")));
            assertEquals(1, runtime.initializations);
            assertEquals(1, runtime.calls);
        }
    }

    @Test
    public void playlistMetadataIsLazyAudioFreeAndIncludedInGroupMetrics() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        String json = YouTubePlaylistImporterTest.page(1, YouTubePlaylistImporterTest.video("abcdefghijk"));
        runtime.action = (request, progress, lines) -> {
            assertTrue(request.buildCommand().contains(YouTubePlaylistImporterTest.URL));
            assertTrue(request.hasOption("--flat-playlist"));
            assertTrue(request.hasOption("--dump-single-json"));
            assertTrue(request.hasOption("--skip-download"));
            assertTrue(request.hasOption("--yes-playlist"));
            assertFalse(request.hasOption("--extract-audio"));
            return json;
        };
        try (YtDlpDownloader.Group group = new YtDlpDownloader.Group(
                runtime, directory.toFile(), "metadata-run", () -> {})) {
            assertThrows(InterruptedException.class, () -> group.readPlaylist(
                    YouTubePlaylistImporterTest.MUSIC_URL, () -> { throw new InterruptedException(); }));
            assertEquals(0, runtime.initializations);
            assertEquals(json, group.readPlaylist(YouTubePlaylistImporterTest.MUSIC_URL, () -> {}));
            assertEquals(1, runtime.calls);
            assertEquals(1, group.peakProcesses());
        }
    }

    @Test
    public void exactSourceVideoBypassesSearchUntilExcludedOrRetrying() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        runtime.action = (request, progress, lines) -> """
                {"entries":[{"id":"12345678901","title":"Song","channel":"Artist","duration":200}]}
                """;
        RemoteTrack direct = new RemoteTrack("youtube:id", "Song", "Artist", "", 1, 200,
                "https://music.youtube.com/watch?v=Abcdefghijk");
        try (YtDlpDownloader downloader = downloader(runtime)) {
            assertEquals("https://www.youtube.com/watch?v=Abcdefghijk",
                    downloader.search(direct, 0, Set.of()));
            assertEquals(0, runtime.initializations);
            assertEquals("https://www.youtube.com/watch?v=12345678901",
                    downloader.search(direct, 0, Set.of("https://youtu.be/Abcdefghijk")));
            assertEquals("https://www.youtube.com/watch?v=12345678901",
                    downloader.search(direct, 1, Set.of()));
            assertEquals(2, runtime.calls);
        }
    }

    @Test
    public void cancellingMetadataGroupStopsOnlyItsOwnedProcess() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        runtime.action = (request, progress, lines) -> {
            started.countDown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            throw new YoutubeDL.CanceledException();
        };
        runtime.onCancel = stopped::countDown;
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (YtDlpDownloader.Group group = new YtDlpDownloader.Group(
                runtime, directory.toFile(), "metadata-run", () -> {})) {
            Future<Boolean> interrupted = executor.submit(() -> {
                try {
                    group.readPlaylist(YouTubePlaylistImporterTest.URL, () -> {});
                    return false;
                } catch (InterruptedException expected) {
                    return true;
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            group.cancel();
            assertTrue(interrupted.get(5, TimeUnit.SECONDS));
            assertFalse(runtime.cancelled.isEmpty());
            assertTrue(runtime.cancelled.stream().allMatch(id -> id.equals(runtime.processId)));
            assertThrows(InterruptedException.class,
                    () -> group.readPlaylist(YouTubePlaylistImporterTest.URL, () -> {}));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void noMatchPerformsOnlyOneNativeAttempt() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        runtime.action = (request, progress, lines) -> "{\"entries\":[]}";
        try (YtDlpDownloader downloader = downloader(runtime)) {
            ImportFailure failure = assertThrows(ImportFailure.class,
                    () -> downloader.search(TRACK, 2, Set.of()));
            assertEquals(ImportFailure.Code.NO_MATCH, failure.code());
            assertEquals(1, runtime.calls);
        }
    }

    @Test
    public void downloadUsesPythonTemplateTagsMp3AndOnlyCleansOwnedFiles() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        List<Integer> percentages = new ArrayList<>();
        Path unrelated = Files.write(directory.resolve("other-run.mp3"),
                "unrelated".getBytes(StandardCharsets.UTF_8));
        runtime.action = (request, progress, lines) -> {
            File template = new File(request.getOption("--output"));
            assertEquals("%(title)s [%(id)s] [" + ImportIds.metadataSignature(TRACK) + "].%(ext)s",
                    template.getName());
            assertEquals("192K", request.getOption("--audio-quality"));
            assertTrue(request.hasOption("--no-continue"));
            assertEquals("0", request.getOption("--retries"));
            assertEquals("0", request.getOption("--fragment-retries"));
            assertEquals("0", request.getOption("--extractor-retries"));
            assertEquals("0", request.getOption("--file-access-retries"));
            Path file = template.toPath().getParent().resolve("Song [abcdefghijk].mp3");
            Files.write(file, new byte[128]);
            progress.accept(42);
            lines.accept("AUDIOPILE_OUTPUT:" + JSONObject.quote(file.toFile().getAbsolutePath()));
            return "";
        };
        File result;
        try (YtDlpDownloader downloader = new YtDlpDownloader(runtime, directory.toFile(),
                "run", () -> {}, percentages::add)) {
            result = downloader.download(TRACK, VIDEO, true);
            assertTrue(result.isFile());
            try (InputStream input = Files.newInputStream(result.toPath())) {
                Mp3Metadata.Tags tags = Mp3Metadata.read(input);
                assertEquals(TRACK.title(), tags.title());
                assertEquals(TRACK.artist(), tags.artist());
                assertEquals(TRACK.album(), tags.album());
                assertEquals(TRACK.songId(), tags.songId());
                assertEquals(VIDEO, tags.youtubeUrl());
            }
            assertEquals(List.of(42, 100), percentages);
        }
        assertFalse(result.exists());
        assertEquals("unrelated", new String(Files.readAllBytes(unrelated), StandardCharsets.UTF_8));
    }

    @Test
    public void quarantinesExactlyReportedOwnedSourceAndPreservesItAfterClose() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        Path[] source = {null};
        Path[] sibling = {null};
        runtime.action = (request, progress, lines) -> {
            Path parent = new File(request.getOption("--output")).toPath().getParent();
            source[0] = Files.write(parent.resolve("source.m4a"), "invalid source".getBytes(StandardCharsets.UTF_8));
            sibling[0] = Files.write(parent.resolve("unreported.m4a"), "other bytes".getBytes(StandardCharsets.UTF_8));
            lines.accept("AUDIOPILE_SOURCE:" + JSONObject.quote(source[0].toFile().getAbsolutePath()));
            throw new IOException("Invalid data found when processing input");
        };
        YtDlpDownloader downloader = downloader(runtime);
        try {
            ImportFailure failure = assertThrows(ImportFailure.class,
                    () -> downloader.download(TRACK, VIDEO, false));
            assertEquals(ImportFailure.Code.INVALID_SOURCE, failure.code());
            assertTrue(downloader.quarantineInvalidSource());
            assertFalse(Files.exists(source[0]));
            assertTrue(Files.exists(sibling[0]));
            assertFalse(downloader.quarantineInvalidSource());
        } finally {
            downloader.close();
        }
        assertFalse(Files.exists(sibling[0]));
        try (Stream<Path> paths = Files.walk(directory)) {
            List<Path> quarantined = paths.filter(path -> path.toString().endsWith(".invalid")).toList();
            assertEquals(1, quarantined.size());
            assertEquals("invalid source", new String(Files.readAllBytes(quarantined.get(0)),
                    StandardCharsets.UTF_8));
        }
    }

    @Test
    public void transientRetryResumesOwnedAttemptWhileFreshDownloadGetsNewDirectory() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        List<Path> attempts = new ArrayList<>();
        runtime.action = (request, progress, lines) -> {
            Path parent = new File(request.getOption("--output")).toPath().getParent();
            attempts.add(parent);
            if (attempts.size() == 1) {
                Files.write(parent.resolve("source.m4a.part"), "partial".getBytes(StandardCharsets.UTF_8));
            } else if (attempts.size() == 2) {
                assertEquals("partial", new String(Files.readAllBytes(parent.resolve("source.m4a.part")),
                        StandardCharsets.UTF_8));
                assertTrue(request.hasOption("--continue"));
            } else {
                assertFalse(Files.exists(attempts.get(0)));
                assertFalse(Files.exists(parent.resolve("source.m4a.part")));
                assertTrue(request.hasOption("--no-continue"));
            }
            throw new java.net.SocketTimeoutException("timed out");
        };
        try (YtDlpDownloader downloader = downloader(runtime)) {
            assertThrows(ImportFailure.class, () -> downloader.download(TRACK, VIDEO, false));
            assertThrows(ImportFailure.class, () -> downloader.download(TRACK, VIDEO, false));
            assertThrows(ImportFailure.class, () -> downloader.download(TRACK, VIDEO, true));
            assertEquals(attempts.get(0), attempts.get(1));
            assertNotEquals(attempts.get(1), attempts.get(2));
            assertEquals(3, runtime.calls);
        }
    }

    @Test
    public void refusesQuarantineOfOutsidePathEvenIfReportedByProcess() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        Path outside = Files.write(directory.resolve("library.mp3"), "published".getBytes(StandardCharsets.UTF_8));
        runtime.action = (request, progress, lines) -> {
            lines.accept("AUDIOPILE_SOURCE:" + JSONObject.quote(outside.toFile().getAbsolutePath()));
            throw new IOException("Unable to obtain file audio codec");
        };
        try (YtDlpDownloader downloader = downloader(runtime)) {
            assertThrows(ImportFailure.class, () -> downloader.download(TRACK, VIDEO, false));
            assertFalse(downloader.quarantineInvalidSource());
        }
        assertEquals("published", new String(Files.readAllBytes(outside), StandardCharsets.UTF_8));
    }

    @Test
    public void cancellationDestroysOnlyOwnedProcessAndPropagatesInterruption() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch stopped = new CountDownLatch(1);
        runtime.action = (request, progress, lines) -> {
            started.countDown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            throw new YoutubeDL.CanceledException();
        };
        runtime.onCancel = stopped::countDown;
        AtomicBoolean requested = new AtomicBoolean();
        YtDlpDownloader downloader = new YtDlpDownloader(runtime, directory.toFile(), "run",
                () -> {
                    if (requested.get()) {
                        throw new InterruptedException();
                    }
                }, ignored -> {});
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Boolean> interrupted = executor.submit(() -> {
                try {
                    downloader.search(TRACK, 0, Set.of());
                    return false;
                } catch (InterruptedException expected) {
                    return true;
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));
            requested.set(true);
            assertTrue(interrupted.get(5, TimeUnit.SECONDS));
            assertFalse(runtime.cancelled.isEmpty());
            assertTrue(runtime.cancelled.stream().allMatch(id -> id.equals(runtime.processId)));
        } finally {
            downloader.close();
            executor.shutdownNow();
        }
    }

    @Test
    public void explicitCancellationBeforeUseDoesNotInitializeNativeRuntime() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        try (YtDlpDownloader downloader = downloader(runtime)) {
            downloader.cancel();
            assertThrows(InterruptedException.class, () -> downloader.search(TRACK, 0, Set.of()));
            assertEquals(0, runtime.initializations);
            assertEquals(0, runtime.calls);
        }
    }

    @Test
    public void stableUpdateIsLazyAndItsVerifiedVersionIsReusedWithoutMoreChecks() throws Exception {
        YtDlpDownloader.StableVersion version = new YtDlpDownloader.StableVersion();
        AtomicInteger checks = new AtomicInteger();
        assertEquals("", version.current());
        assertEquals("2026.11.26", version.require(() -> {
            checks.incrementAndGet();
            return "2026.11.26";
        }));
        assertEquals("2026.11.26", version.require(() -> {
            checks.incrementAndGet();
            return "different";
        }));
        assertEquals(1, checks.get());
        assertEquals("2026.11.26", version.current());
    }

    @Test
    public void failedStableCheckStaysExplicitAndIsNotRetriedWithinSongAttempts() {
        YtDlpDownloader.StableVersion version = new YtDlpDownloader.StableVersion();
        YtDlpDownloader.JobUpdate job = new YtDlpDownloader.JobUpdate(version);
        AtomicInteger checks = new AtomicInteger();
        SongRetryHandler.Operation<String> update = () -> {
            checks.incrementAndGet();
            throw new IOException("upstream unavailable");
        };
        ImportFailure first = assertThrows(ImportFailure.class, () -> job.require(update));
        ImportFailure second = assertThrows(ImportFailure.class, () -> job.require(update));
        assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE, first.code());
        assertSame(first, second);
        assertEquals(1, checks.get());
        assertEquals("", version.current());
    }

    @Test
    public void nextJobRetriesFailedUpdateThenSharesSuccessfulVersionProcessWide() throws Exception {
        YtDlpDownloader.StableVersion version = new YtDlpDownloader.StableVersion();
        YtDlpDownloader.JobUpdate firstJob = new YtDlpDownloader.JobUpdate(version);
        YtDlpDownloader.JobUpdate secondJob = new YtDlpDownloader.JobUpdate(version);
        AtomicInteger checks = new AtomicInteger();
        SongRetryHandler.Operation<String> updater = () -> {
            if (checks.incrementAndGet() == 1) {
                throw new IOException("upstream unavailable");
            }
            return "2026.11.26";
        };
        assertThrows(ImportFailure.class, () -> firstJob.require(updater));
        assertThrows(ImportFailure.class, () -> firstJob.require(updater));
        assertEquals(1, checks.get());
        assertEquals("2026.11.26", secondJob.require(updater));
        assertEquals("2026.11.26", new YtDlpDownloader.JobUpdate(version).require(updater));
        assertEquals("2026.11.26", firstJob.require(updater));
        assertEquals(2, checks.get());
    }

    @Test
    public void closeBoundsOnlyThisCompletedOwnersQuarantines() throws Exception {
        FakeRuntime runtime = new FakeRuntime();
        Path other = Files.createDirectories(directory.resolve("other-active-owner"));
        Path untouched = Files.write(other.resolve("keep.invalid"), new byte[]{1});
        runtime.action = (request, progress, lines) -> {
            Path parent = new File(request.getOption("--output")).toPath().getParent();
            Path source = Files.write(parent.resolve("source.m4a"), new byte[]{1});
            lines.accept("AUDIOPILE_SOURCE:" + JSONObject.quote(source.toFile().getAbsolutePath()));
            throw new IOException("Unable to obtain file audio codec");
        };
        YtDlpDownloader downloader = downloader(runtime);
        try {
            for (int index = 0; index < 12; index++) {
                assertThrows(ImportFailure.class, () -> downloader.download(TRACK, VIDEO, true));
                assertTrue(downloader.quarantineInvalidSource());
            }
            try (Stream<Path> paths = Files.walk(directory)) {
                assertEquals(13, paths.filter(path -> path.toString().endsWith(".invalid")).count());
            }
        } finally {
            downloader.close();
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            assertEquals(11, paths.filter(path -> path.toString().endsWith(".invalid")).count());
        }
        assertTrue(Files.exists(untouched));
    }

    private YtDlpDownloader downloader(FakeRuntime runtime) {
        return new YtDlpDownloader(runtime, directory.toFile(), "run", () -> {}, ignored -> {});
    }

    private interface Action {
        String execute(YoutubeDLRequest request, IntConsumer progress, Consumer<String> lines) throws Exception;
    }

    private static final class FakeRuntime implements YtDlpDownloader.Runtime {
        private int initializations;
        private int calls;
        private volatile String processId;
        private final List<String> cancelled = java.util.Collections.synchronizedList(new ArrayList<>());
        private Action action;
        private Runnable onCancel = () -> {};

        @Override
        public void initialize() {
            initializations++;
        }

        @Override
        public String execute(YoutubeDLRequest request, String processId, IntConsumer progress,
                              Consumer<String> lines) throws Exception {
            this.processId = processId;
            calls++;
            return action.execute(request, progress, lines);
        }

        @Override
        public void cancel(String processId) {
            cancelled.add(processId);
            onCancel.run();
        }
    }
}
