package com.audiopile.core.downloader;

import com.audiopile.core.importing.ImportFailure;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
/** In-memory HTTP responses exercise range validation, resumability and owned connection cleanup. */
public class HttpAudioDownloaderTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String URL = "https://example.test/audio";

    @Test public void truncatedResponseResumesOnlyAtValidatedOffset() throws Exception {
        FakeConnection first = new FakeConnection(200, "ab", 4, null);
        FakeConnection rest = new FakeConnection(206, "cd", 2, "bytes 2-3/4");
        var queue = new ArrayDeque<>(List.of(first, rest));
        File file = temp.newFile();
        try (var transfer = new HttpAudioDownloader(url -> queue.remove(), () -> {})) {
            assertEquals(ImportFailure.Code.TRANSIENT, assertThrows(ImportFailure.class,
                    () -> transfer.download(URL, file, true, ignored -> {})).code());
            transfer.download(URL, file, true, ignored -> {});
        }
        assertEquals("abcd", text(file));
        assertEquals("bytes=0-10485759", first.getRequestProperty("Range"));
        assertEquals("bytes=2-10485761", rest.getRequestProperty("Range"));
        assertTrue(first.disconnected && rest.disconnected);
    }

    @Test public void fullResponseRestartsAndFreshAttemptsNeverAppend() throws Exception {
        for (boolean fresh : List.of(false, true)) {
            FakeConnection first = new FakeConnection(200, "ab", 4, null);
            FakeConnection replacement = new FakeConnection(200, "new", 3, null);
            var queue = new ArrayDeque<>(List.of(first, replacement));
            File file = temp.newFile();
            try (var transfer = new HttpAudioDownloader(url -> queue.remove(), () -> {})) {
                assertThrows(ImportFailure.class, () -> transfer.download(URL, file, true, ignored -> {}));
                transfer.download(URL, file, !fresh, ignored -> { throw new IllegalStateException(); });
            }
            assertEquals("new", text(file));
            assertEquals(fresh ? "bytes=0-10485759" : "bytes=2-10485761", replacement.getRequestProperty("Range"));
        }
    }

    @Test public void boundedSourceRangesCompleteWithoutConsumingTrackRetries() throws Exception {
        FakeConnection first = new FakeConnection(206, "ab", 2, "bytes 0-1/6");
        FakeConnection second = new FakeConnection(206, "cd", 2, "bytes 2-3/6");
        FakeConnection third = new FakeConnection(206, "ef", 2, "bytes 4-5/6");
        var queue = new ArrayDeque<>(List.of(first, second, third));
        File file = temp.newFile();
        try (var transfer = new HttpAudioDownloader(url -> queue.remove(), () -> {})) {
            transfer.download(URL, file, false, ignored -> {});
        }
        assertEquals("abcdef", text(file));
        assertEquals("bytes=0-10485759", first.getRequestProperty("Range"));
        assertEquals("bytes=2-5", second.getRequestProperty("Range"));
        assertEquals("bytes=4-5", third.getRequestProperty("Range"));
    }

    @Test public void requestsTenMibChunksAndCapsLastRangeAtSourceEnd() throws Exception {
        byte[] chunk = new byte[10 * 1024 * 1024];
        java.util.Arrays.fill(chunk, (byte) 7);
        FakeConnection first = new FakeConnection(206, chunk, chunk.length, "bytes 0-10485759/10485763");
        FakeConnection last = new FakeConnection(206, "end", 3, "bytes 10485760-10485762/10485763");
        var queue = new ArrayDeque<>(List.of(first, last));
        File file = temp.newFile();
        try (var transfer = new HttpAudioDownloader(url -> queue.remove(), () -> {})) {
            transfer.download(URL, file, false, ignored -> {});
        }
        assertEquals("bytes=0-10485759", first.getRequestProperty("Range"));
        assertEquals("bytes=10485760-10485762", last.getRequestProperty("Range"));
        byte[] downloaded = Files.readAllBytes(file.toPath());
        assertArrayEquals(chunk, java.util.Arrays.copyOf(downloaded, chunk.length));
        assertEquals("end", new String(downloaded, chunk.length, 3, StandardCharsets.UTF_8));
        assertEquals(10485763, downloaded.length);
        assertTrue(queue.isEmpty());
    }

    @Test public void oversizedRangeResponseIsRejectedBeforeWriting() throws Exception {
        FakeConnection oversized = new FakeConnection(206, "bad", 10485761, "bytes 0-10485760/10485761");
        File file = temp.newFile();
        try (var transfer = new HttpAudioDownloader(url -> oversized, () -> {})) {
            assertEquals(ImportFailure.Code.INVALID_SOURCE, assertThrows(ImportFailure.class,
                    () -> transfer.download(URL, file, false, ignored -> {})).code());
        }
        assertEquals(0, file.length());
        assertTrue(oversized.disconnected);
    }

    @Test public void invalidRangeFailsBeforeAppendingAndCancelledOwnerDoesNotAffectAnother() throws Exception {
        File file = temp.newFile();
        FakeConnection first = new FakeConnection(200, "ab", 4, null);
        FakeConnection invalid = new FakeConnection(206, "cd", 2, "bytes 0-1/4");
        var queue = new ArrayDeque<>(List.of(first, invalid));
        try (var transfer = new HttpAudioDownloader(url -> queue.remove(), () -> {})) {
            assertThrows(ImportFailure.class, () -> transfer.download(URL, file, true, ignored -> {}));
            assertEquals(ImportFailure.Code.INVALID_SOURCE, assertThrows(ImportFailure.class,
                    () -> transfer.download(URL, file, true, ignored -> {})).code());
            assertEquals("ab", text(file));
            transfer.close();
            assertThrows(InterruptedException.class, () -> transfer.download(URL, file, true, ignored -> {}));
        }
        try (var other = new HttpAudioDownloader(url -> new FakeConnection(200, "ok", 2, null), () -> {})) {
            other.download(URL, file, false, ignored -> {});
        }
        assertEquals("ok", text(file));
    }

    private static String text(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    static final class FakeConnection extends HttpURLConnection {
        final byte[] bytes;
        final int status;
        final long length;
        final String range;
        boolean disconnected;
        FakeConnection(int status, String text, long length, String range) throws java.net.MalformedURLException {
            this(status, text.getBytes(StandardCharsets.UTF_8), length, range);
        }
        FakeConnection(int status, byte[] bytes, long length, String range) throws java.net.MalformedURLException {
            super(new URL(HttpAudioDownloaderTest.URL));
            this.bytes = bytes; this.status = status; this.length = length; this.range = range;
        }
        @Override public int getResponseCode() { return status; }
        @Override public long getContentLengthLong() { return length; }
        @Override public String getHeaderField(String name) { return name.equals("Content-Range") ? range : null; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() {}
    }
}
