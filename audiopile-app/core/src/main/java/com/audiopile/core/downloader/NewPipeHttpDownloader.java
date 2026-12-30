package com.audiopile.core.downloader;

import com.audiopile.core.importing.ImportFailure;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
/**
 * Bounded metadata HTTP transport for NewPipe; interrupted extraction threads own their requests.
 * Enforces connect/read timeouts, a 16 MiB response cap and thread-interrupt cancellation, and converts network
 * failures into {@link ImportFailure} values that the retry handler understands.
 */
final class NewPipeHttpDownloader extends Downloader {
    private static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;
    static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    /** Execute one SDK request and close its connection after bounded response reads.
     * Worker-owned thread interruption is checked before I/O and between chunks; sockets time out.
     */
    @Override public Response execute(Request request) throws IOException {
        interrupted();
        HttpURLConnection connection = (HttpURLConnection) URI.create(request.url()).toURL().openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(10_000);
        connection.setRequestMethod(request.httpMethod());
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        connection.setRequestProperty("Accept-Encoding", "identity");
        for (Map.Entry<String, List<String>> header : request.headers().entrySet()) {
            connection.setRequestProperty(header.getKey(), String.join(", ", header.getValue()));
        }
        try {
            byte[] body = request.dataToSend();
            if (body != null) {
                connection.setDoOutput(true);
                try (java.io.OutputStream output = connection.getOutputStream()) { output.write(body); }
            }
            int status = connection.getResponseCode();
            InputStream response = status < 400 ? connection.getInputStream() : connection.getErrorStream();
            String text = "";
            if (response != null) {
                try (InputStream input = response; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[32768];
                    for (int count; (count = input.read(buffer)) != -1;) {
                        interrupted();
                        if (output.size() + count > MAX_RESPONSE_BYTES) {
                            throw ImportFailure.sourceUnavailable("The source metadata is too large.");
                        }
                        output.write(buffer, 0, count);
                    }
                    text = output.toString(StandardCharsets.UTF_8.name());
                }
            }
            interrupted();
            return new Response(status, connection.getResponseMessage(), connection.getHeaderFields(),
                    text, connection.getURL().toString());
        } catch (IOException network) {
            interrupted();
            if (network instanceof ImportFailure failure) throw failure;
            throw new ImportFailure(ImportFailure.Code.TRANSIENT, -1, "The metadata request was interrupted.");
        } finally {
            connection.disconnect();
        }
    }

    /** Throw InterruptedIOException if the extraction thread was interrupted, so cancellation aborts a request mid-read. */
    private static void interrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Extraction cancelled.");
    }
}
