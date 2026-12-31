package com.audiopile.app.importing.audio;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.core.downloader.M4aRepackager;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.ProviderTrack;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Opt-in real Android container/tag/decode checks of core's M4A output, using bundled synthetic audio and owned cache files. */
@RunWith(AndroidJUnit4.class)
public class AudioContainerIntegrityTest {
    private static final ProviderTrack TRACK = new ProviderTrack(
            "youtube:616263", "Caf\u00e9", "Artist & Guest", "Album", 1, 2, "");
    private static final String URL = "https://www.youtube.com/watch?v=abcdefghijk";
    private File directory;

    @Before public void createOwnedDirectory() throws Exception {
        directory = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getCacheDir().toPath(), "audio-integrity-").toFile();
    }

    @After public void removeOwnedFiles() throws Exception {
        if (directory == null) return;
        File[] files = directory.listFiles();
        if (files != null) for (File file : files) Files.deleteIfExists(file.toPath());
        Files.deleteIfExists(directory.toPath());
    }

    @Test(timeout = 20_000) public void fragmentedAacRetainsTagsSamplesDecodingAndSeekingAfterPreparation() throws Exception {
        assertRoundTrip(fixture());
    }

    static void assertRoundTrip(File file) throws Exception {
        byte[] sourceSamples = encodedSamples(file);
        assertThrows(AudioMetadata.InvalidAudioException.class,
                () -> AudioMetadata.write(file, TRACK, URL));
        M4aRepackager.prepare(file, AudioFormat.M4A, () -> {});
        AudioMetadata.write(file, TRACK, URL);
        assertArrayEquals(sourceSamples, encodedSamples(file));
        try (InputStream input = Files.newInputStream(file.toPath())) {
            assertEquals(new AudioMetadata.Tags(TRACK.title(), TRACK.artist(), TRACK.album(), TRACK.trackId(), URL),
                    AudioMetadata.read(input, file.getName()));
        }
        assertPlatformTags(file);
        assertDecodingAndSeeking(file);
    }

    @Test(timeout = 20_000) public void cancellationPreservesSourceAndRemovesIncompleteContainer() throws Exception {
        assertCancellation(fixture());
    }

    static void assertCancellation(File file) throws Exception {
        byte[] original = Files.readAllBytes(file.toPath());
        AtomicInteger checks = new AtomicInteger();
        assertThrows(InterruptedException.class, () -> M4aRepackager.prepare(file, AudioFormat.M4A, () -> {
            if (checks.incrementAndGet() >= 4) throw new InterruptedException();
        }));
        assertArrayEquals(original, Files.readAllBytes(file.toPath()));
        File[] pending = file.getParentFile().listFiles((parent, name) -> name.startsWith("container-"));
        assertNotNull(pending);
        assertEquals(0, pending.length);
    }

    private File fixture() throws Exception {
        File file = new File(directory, "fixture.m4a");
        try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext()
                .getAssets().open("fragmented-aac.m4a")) {
            Files.copy(input, file.toPath());
        }
        return file;
    }

    static byte[] encodedSamples(File file) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try (FileInputStream input = new FileInputStream(file)) {
            extractor.setDataSource(input.getFD());
            extractor.selectTrack(audioTrack(extractor));
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            ByteBuffer buffer = ByteBuffer.allocateDirect(1024 * 1024);
            int samples = 0;
            while (true) {
                buffer.clear();
                int size = extractor.readSampleData(buffer, 0);
                if (size < 0) break;
                buffer.position(0);
                buffer.limit(size);
                hash.update(buffer);
                samples++;
                assertTrue("The synthetic fixture must terminate.", samples < 1000);
                if (!extractor.advance()) break;
            }
            assertTrue("The fixture must expose encoded audio samples.", samples > 0);
            return hash.digest();
        } finally { extractor.release(); }
    }

    private static void assertPlatformTags(File file) throws Exception {
        MediaMetadataRetriever reader = new MediaMetadataRetriever();
        try (FileInputStream input = new FileInputStream(file)) {
            reader.setDataSource(input.getFD());
            assertEquals(TRACK.title(), reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            assertEquals(TRACK.artist(), reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            assertEquals(TRACK.album(), reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
        } finally { reader.release(); }
    }

    static void assertDecodingAndSeeking(File file) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        try (FileInputStream input = new FileInputStream(file)) {
            extractor.setDataSource(input.getFD());
            int track = audioTrack(extractor);
            MediaFormat format = extractor.getTrackFormat(track);
            extractor.selectTrack(track);
            assertTrue("Actual AAC decoding must produce PCM buffers.", decodedBuffers(extractor, format) >= 12);
            extractor.seekTo(format.getLong(MediaFormat.KEY_DURATION) / 2, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            assertTrue("Seeking must still locate audio.", extractor.readSampleData(ByteBuffer.allocateDirect(65536), 0) > 0);
        } finally { extractor.release(); }
    }

    private static int decodedBuffers(MediaExtractor extractor, MediaFormat format) throws Exception {
        MediaCodec decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
        try {
            decoder.configure(format, null, null, 0);
            decoder.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadline = System.nanoTime() + 8_000_000_000L;
            int decoded = 0;
            boolean end = false;
            while (decoded < 12 && System.nanoTime() < deadline) {
                int slot = end ? -1 : decoder.dequeueInputBuffer(10_000);
                if (slot >= 0) {
                    ByteBuffer buffer = decoder.getInputBuffer(slot);
                    assertNotNull(buffer);
                    buffer.clear();
                    int size = extractor.readSampleData(buffer, 0);
                    end = size < 0;
                    decoder.queueInputBuffer(slot, 0, Math.max(0, size),
                            end ? 0 : extractor.getSampleTime(), end ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    if (!end) extractor.advance();
                }
                slot = decoder.dequeueOutputBuffer(info, 10_000);
                if (slot >= 0) {
                    if (info.size > 0) decoded++;
                    decoder.releaseOutputBuffer(slot, false);
                }
            }
            decoder.stop();
            return decoded;
        } finally { decoder.release(); }
    }

    private static int audioTrack(MediaExtractor extractor) {
        for (int track = 0; track < extractor.getTrackCount(); track++) {
            String mime = extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) return track;
        }
        throw new AssertionError("The fixture has no audio track.");
    }
}
