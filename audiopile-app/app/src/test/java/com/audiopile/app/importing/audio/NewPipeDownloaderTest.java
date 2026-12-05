package com.audiopile.app.importing.audio;

import com.audiopile.app.importing.AudioCandidate;
import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.ImportMetrics;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.SongRetryHandler;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException;
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException;
import org.schabi.newpipe.extractor.exceptions.ParsingException;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Downloader ownership and source selection use fake extraction/HTTP and synthetic container data. */
public class NewPipeDownloaderTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final AudioSettings SETTINGS = new AudioSettings(AudioFormat.M4A, 192);
    private static final String VIDEO = AudioMetadataTest.VIDEO;
    private static final RemoteTrack TRACK = new RemoteTrack("id", "Example", "Artist", "", 1, 200, VIDEO);

    @Test public void originalVideoBypassesSearchAndExcludedSourceFallsBack() throws Exception {
        FakeExtractor extractor = new FakeExtractor();
        try (var group = group(extractor, AudioMetadataTest.m4a());
             var child = group.open(TRACK, ignored -> {})) {
            assertEquals(VIDEO, child.search(TRACK, 0, Set.of()));
            assertEquals(0, extractor.searches);
            assertEquals("https://www.youtube.com/watch?v=ABCDEFGHIJK", child.search(TRACK, 1, Set.of(VIDEO)));
            assertEquals(1, extractor.searches);
        }
    }

    @Test public void downloadsNativeM4aTagsItAndReextractsCompletedOrFreshAttempts() throws Exception {
        FakeExtractor extractor = new FakeExtractor();
        File parent = temp.newFolder();
        byte[] source = AudioMetadataTest.m4a();
        ImportMetrics metrics = new ImportMetrics("test");
        try (var group = new NewPipeDownloader.Group(parent, "test", SETTINGS, () -> {}, extractor,
                url -> new HttpAudioTransferTest.FakeConnection(200, source, source.length, null),
                (file, format, stop) -> {}, image -> image, metrics);
             var child = group.open(TRACK, ignored -> { throw new IllegalStateException("observer"); })) {
            File output = child.download(TRACK, VIDEO, false);
            assertTrue(output.getName().endsWith(".m4a"));
            try (var input = Files.newInputStream(output.toPath())) {
                assertEquals("Example", AudioMetadata.read(input, output.getName()).title());
            }
            child.download(TRACK, VIDEO, false);
            child.download(TRACK, VIDEO, true);
            assertEquals(3, extractor.streamReads);
            assertEquals(1, group.peakOperations());
            for (String stage : List.of("source_streams", "audio_transfer", "container_prepare", "audio_tag")) {
                assertEquals(3, metrics.snapshot().stages().get(stage).calls());
                assertEquals(0, metrics.snapshot().stages().get(stage).failures());
            }
        }
        assertEquals(0, parent.list().length);
    }

    @Test public void invalidAudioIsQuarantinedAndMissingPreferredContainerFailsExplicitly() throws Exception {
        FakeExtractor extractor = new FakeExtractor();
        try (var group = group(extractor, new byte[]{1, 2, 3});
             var child = group.open(TRACK, ignored -> {})) {
            assertEquals(ImportFailure.Code.INVALID_SOURCE,
                    assertThrows(ImportFailure.class, () -> child.download(TRACK, VIDEO, false)).code());
            assertTrue(child.quarantineInvalidSource());
            assertFalse(child.quarantineInvalidSource());
            extractor.offered = List.of(new AudioFormat.Stream("https://example.test/opus", AudioFormat.WEBM, 160));
            assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE,
                    assertThrows(ImportFailure.class, () -> child.download(TRACK, VIDEO, true)).code());
        }
    }

    @Test public void cancellingMetadataJoinsOnlyItsOwnerAndLeavesOtherGroupsUsable() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        FakeExtractor blocking = new FakeExtractor() {
            @Override public RemotePlaylist playlist(Playlist p, SongRetryHandler.Cancellation stop) throws Exception {
                started.countDown();
                new CountDownLatch(1).await();
                throw new AssertionError("Cancellation must interrupt extraction.");
            }
        };
        var executor = Executors.newSingleThreadExecutor();
        try (var owner = group(blocking, AudioMetadataTest.m4a());
             var other = group(new FakeExtractor(), AudioMetadataTest.m4a())) {
            var future = executor.submit(() -> owner.readPlaylist(new Playlist(
                    "https://www.youtube.com/playlist?list=PLtest"), () -> {}));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            owner.close();
            var error = assertThrows(java.util.concurrent.ExecutionException.class, () -> future.get(5, TimeUnit.SECONDS));
            assertTrue(error.getCause() instanceof InterruptedException);
            try (var child = other.open(TRACK, ignored -> {})) {
                assertEquals(VIDEO, child.search(TRACK, 0, Set.of()));
            }
        } finally { executor.shutdownNow(); }
    }

    @Test public void playlistParsingFailuresAreDistinctFromAccessAndTransportFailures() throws Exception {
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED,
                playlistFailure(new ParsingException("Unexpected playlist data")).code());
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED,
                playlistFailure(new Exception("Extractor failed", new ParsingException("Unexpected data"))).code());
        assertNotEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED,
                playlistFailure(new ContentNotAvailableException("Unavailable")).code());
        assertNotEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED,
                playlistFailure(new ParsingException("Network error", new java.net.SocketTimeoutException())).code());
        assertEquals(ImportFailure.Code.AUTH_REQUIRED,
                playlistFailure(new AgeRestrictedContentException("Sign in")).code());
        assertEquals(ImportFailure.Code.RATE_LIMITED,
                playlistFailure(new ReCaptchaException("Verification required", "https://example.test")).code());
    }

    private ImportFailure playlistFailure(Exception error) throws Exception {
        FakeExtractor extractor = new FakeExtractor() {
            @Override public RemotePlaylist playlist(Playlist p, SongRetryHandler.Cancellation stop) throws Exception {
                throw error;
            }
        };
        try (var group = group(extractor, AudioMetadataTest.m4a())) {
            return assertThrows(ImportFailure.class, () -> group.readPlaylist(new Playlist(
                    "https://www.youtube.com/playlist?list=PLtest"), () -> {}));
        }
    }

    private NewPipeDownloader.Group group(FakeExtractor extractor, byte[] source) throws Exception {
        return new NewPipeDownloader.Group(temp.newFolder(), "test", SETTINGS, () -> {}, extractor,
                url -> new HttpAudioTransferTest.FakeConnection(200, source, source.length, null),
                (file, format, stop) -> {});
    }

    @Test public void containerPreparationRunsBeforeTaggingAndPublishesItsOutput() throws Exception {
        byte[] source = new byte[]{1, 2, 3};
        byte[] prepared = AudioMetadataTest.m4a();
        try (var group = new NewPipeDownloader.Group(temp.newFolder(), "test", SETTINGS, () -> {},
                new FakeExtractor(), url -> new HttpAudioTransferTest.FakeConnection(200, source, source.length, null),
                (file, format, stop) -> {
                    assertEquals(AudioFormat.M4A, format);
                    assertArrayEquals(source, Files.readAllBytes(file.toPath()));
                    Files.write(file.toPath(), prepared);
                });
             var child = group.open(TRACK, ignored -> {})) {
            File output = child.download(TRACK, VIDEO, false);
            try (var input = Files.newInputStream(output.toPath())) {
                assertEquals("id", AudioMetadata.read(input, output.getName()).songId());
            }
        }
    }

    @Test public void artworkOffSkipsImageRequestsForNewAndReusedAudio() throws Exception {
        byte[] source = AudioMetadataTest.m4a();
        RemoteTrack original = TRACK.withArtwork("https://images.example/original.jpg", "");
        List<String> reads = new java.util.ArrayList<>();
        try (var group = new NewPipeDownloader.Group(temp.newFolder(), "no-cover", SETTINGS, () -> {},
                new FakeExtractor(), url -> {
                    reads.add(url);
                    return new HttpAudioTransferTest.FakeConnection(200, source, source.length, null);
                }, (file, format, stop) -> {}, image -> {
                    throw new AssertionError("Artwork decoding must remain disabled.");
                });
             var child = group.open(original, ignored -> {})) {
            File output = child.download(original, VIDEO, false);
            assertNull(child.artwork(original));
            try (var input = Files.newInputStream(output.toPath())) {
                assertEquals(0, AudioMetadata.readArtwork(input, output.getName()).length);
            }
            assertEquals(List.of("https://example.test/audio"), reads);
        }
    }

    @Test public void embedsOriginalRecordingArtworkAfterContainerPreparation() throws Exception {
        byte[] source = AudioMetadataTest.m4a();
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 4, (byte) 0xff, (byte) 0xd9};
        RemoteTrack original = TRACK.withArtwork("https://images.example/original.jpg", "");
        List<String> reads = new java.util.ArrayList<>();
        try (var group = new NewPipeDownloader.Group(temp.newFolder(), "cover",
                new AudioSettings(AudioFormat.M4A, 192, true), () -> {},
                new FakeExtractor(), url -> {
                    reads.add(url);
                    byte[] content = url.endsWith(".jpg") ? new byte[]{1} : source;
                    return new HttpAudioTransferTest.FakeConnection(200, content, content.length, null);
                }, (file, format, stop) -> {}, image -> jpeg);
             var child = group.open(original, ignored -> {})) {
            File output = child.download(original, VIDEO, false);
            try (var input = Files.newInputStream(output.toPath())) {
                assertArrayEquals(jpeg, AudioMetadata.readArtwork(input, output.getName()));
            }
            assertEquals(List.of("https://example.test/audio", "https://images.example/original.jpg"), reads);
        }
    }

    private static class FakeExtractor implements NewPipeDownloader.Extractor {
        int searches;
        int streamReads;
        List<AudioFormat.Stream> offered = List.of(
                new AudioFormat.Stream("https://example.test/audio", AudioFormat.M4A, 128));
        @Override public List<AudioCandidate> search(String query, SongRetryHandler.Cancellation stop) {
            searches++;
            return List.of(new AudioCandidate("https://www.youtube.com/watch?v=ABCDEFGHIJK", "Example", "Artist", 200, ""));
        }
        @Override public List<AudioFormat.Stream> streams(String url, SongRetryHandler.Cancellation stop) {
            streamReads++;
            return offered;
        }
        @Override public RemotePlaylist playlist(Playlist playlist, SongRetryHandler.Cancellation stop) throws Exception {
            throw new AssertionError("No metadata extraction expected.");
        }
    }
}
