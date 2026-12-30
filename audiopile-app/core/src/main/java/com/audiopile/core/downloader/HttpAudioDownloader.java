package com.audiopile.core.downloader;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/**
 * Downloads one direct Audio stream over HTTPS into a local file in 10 MiB range requests.
 * Responsible for validating every range response (Content-Range must start at the requested offset and the total must stay
 * constant), resuming a partial file for the same URL, mapping HTTP statuses to {@link ImportFailure} codes, and aborting
 * promptly when cancelled by disconnecting the connection it owns.
 */
final class HttpAudioDownloader implements AutoCloseable {
    /** Opens (but does not connect) a connection for a URL; replaceable so tests can serve canned responses. */
    interface IConnections { HttpURLConnection open(String url) throws IOException; }
    private static final long CHUNK_BYTES = 10L * 1024 * 1024;
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    private final IConnections connections;
    private final ICancellation stop;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile HttpURLConnection active;
    private String previousUrl = "";
    // total is the full resource length (-1 if unknown); end is the exclusive end offset of this response body.
    private record ResponseLength(long total, long end) {}

    /** The production connection opener: a plain {@link HttpURLConnection} for the URL. */
    static HttpURLConnection openConnection(String url) throws IOException {
        return (HttpURLConnection) URI.create(url).toURL().openConnection();
    }

    /** Bind the downloader to its connection factory and the job's cancellation check. */
    HttpAudioDownloader(IConnections connections, ICancellation stop) {
        this.connections = connections;
        this.stop = stop;
    }

    /** Request bounded chunks from byte zero, resuming only the same source after a validated 206.
     * A full 200 replaces partial data; short reads remain resumable without mixing invalid ranges.
     */
    void download(String url, File file, boolean resume, IntConsumer progress) throws Exception {
        check();
        URI source = URI.create(url);
        if (!"https".equals(source.getScheme()) || source.getHost() == null || source.getUserInfo() != null) {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "The audio source URL is invalid.");
        }
        long offset = resume && previousUrl.equals(url) && file.isFile() ? file.length() : 0;
        previousUrl = url;
        long expectedTotal = -1;
        while (true) {
            check();
            HttpURLConnection connection;
            try { connection = connections.open(url); }
            catch (IOException network) { check(); throw transientFailure(); }
            active = connection;
            try {
                connection.setConnectTimeout(15_000);
                connection.setReadTimeout(15_000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)");
                long end = offset + CHUNK_BYTES - 1;
                if (expectedTotal > 0) end = Math.min(end, expectedTotal - 1);
                connection.setRequestProperty("Range", "bytes=" + offset + "-" + end);
                check();
                int status;
                try { status = connection.getResponseCode(); }
                catch (IOException network) { check(); throw transientFailure(); }
                ResponseLength length = responseLength(connection, status, offset, end);
                if (status == HttpURLConnection.HTTP_OK) offset = 0;
                else if (expectedTotal >= 0 && expectedTotal != length.total()) {
                    throw new ImportFailure(ImportFailure.Code.INVALID_SOURCE, status, "The source audio length changed.");
                }
                expectedTotal = length.total();
                long written = transfer(connection, file, offset, length.total(), progress);
                if (length.end() >= 0 && written > length.end()) {
                    throw new ImportFailure(ImportFailure.Code.INVALID_SOURCE, status, "The audio response exceeded its range.");
                }
                if (written <= offset || (length.end() >= 0 && written != length.end())) throw transientFailure();
                if (length.total() < 0 || written == length.total()) return;
                offset = written;
            } finally {
                connection.disconnect();
                if (active == connection) active = null;
            }
        }
    }

    /**
     * Append one response body to the file (truncating when offset is 0), reporting progress capped at 99 so the caller owns 100.
     * The file is fsynced before returning so a later resume sees the bytes; read errors become transient failures
     * unless the job was cancelled, in which case the cancellation wins. Returns the new total byte count in the file.
     */
    private long transfer(HttpURLConnection connection, File file, long offset, long total,
            IntConsumer progress) throws Exception {
        InputStream response;
        try { response = connection.getInputStream(); }
        catch (IOException network) { check(); throw transientFailure(); }
        try (InputStream input = response; FileOutputStream output = new FileOutputStream(file, offset > 0)) {
            byte[] buffer = new byte[65536];
            long written = offset;
            while (true) {
                check();
                int count;
                try { count = input.read(buffer); }
                catch (IOException network) { check(); throw transientFailure(); }
                if (count < 0) break;
                output.write(buffer, 0, count);
                written += count;
                if (total > 0) {
                    try { progress.accept((int) Math.min(99, written * 100 / total)); }
                    catch (RuntimeException ignored) { /* Observers cannot abort transfer cleanup. */ }
                }
            }
            output.getFD().sync();
            check();
            return written;
        }
    }

    /**
     * Validate a response status and derive its length. A 200 means the server ignored the range and sent the whole resource;
     * a 206 must carry a Content-Range starting at the requested offset, ending within the requested range and below the total,
     * with a matching Content-Length. Other statuses are mapped to the matching failure code.
     */
    private static ResponseLength responseLength(HttpURLConnection connection, int status, long offset,
            long requestedEnd) throws ImportFailure {
        if (status == HttpURLConnection.HTTP_OK) {
            long total = connection.getContentLengthLong();
            return new ResponseLength(total, total);
        }
        if (status == HttpURLConnection.HTTP_PARTIAL) {
            Matcher range = RANGE.matcher(String.valueOf(connection.getHeaderField("Content-Range")));
            try {
                if (range.matches() && Long.parseLong(range.group(1)) == offset) {
                    long end = Long.parseLong(range.group(2));
                    long total = Long.parseLong(range.group(3));
                    long length = connection.getContentLengthLong();
                    if (end >= offset && end <= requestedEnd && end < total
                            && (length < 0 || length == end - offset + 1)) {
                        return new ResponseLength(total, end + 1);
                    }
                }
            } catch (NumberFormatException invalid) {
                // A malformed range cannot be appended to an existing source.
            }
            throw new ImportFailure(ImportFailure.Code.INVALID_SOURCE, status, "The audio range response is invalid.");
        }
        ImportFailure.Code code = status == 429 ? ImportFailure.Code.RATE_LIMITED
                : status == 401 ? ImportFailure.Code.AUTH_REQUIRED
                : status == 403 ? ImportFailure.Code.ACCESS_DENIED
                : status == 408 || status >= 500 ? ImportFailure.Code.TRANSIENT : ImportFailure.Code.SOURCE_UNAVAILABLE;
        throw new ImportFailure(code, status, "The audio request failed: " + code.value() + ".");
    }

    /** The retryable failure used for any network interruption mid-transfer, so the retry handler can resume the file. */
    private static ImportFailure transientFailure() {
        return new ImportFailure(ImportFailure.Code.TRANSIENT, -1, "The audio transfer was interrupted.");
    }

    /** Throw InterruptedException if this downloader was closed or the thread interrupted, then defer to the job's cancellation check. */
    private void check() throws InterruptedException {
        if (cancelled.get() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        stop.check();
    }

    /** Cancel the downloader and disconnect the in-flight connection so a blocked read or response wait aborts at once. */
    @Override public void close() {
        cancelled.set(true);
        HttpURLConnection connection = active;
        if (connection != null) connection.disconnect();
    }
}
