package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
/** Bounded HTTP transport with an injected provider redirect policy and deterministic cleanup. */
public final class HttpPlaylistPageReader implements IPlaylistPageReader {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private final IRedirectPolicy redirects;

    @FunctionalInterface public interface IRedirectPolicy {
        String validate(String original, String target) throws Exception;
    }

    public HttpPlaylistPageReader(IRedirectPolicy redirects) {
        this.redirects = redirects;
    }

    /** Load one bounded public document, checking cancellation between reads and redirects.
     * Socket timeouts bound blocked I/O; owned streams and connections close on every outcome.
     */
    @Override public String read(String url, ICancellation cancellation) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        String current = redirects.validate(url, url);
        for (int count = 0; count <= 3; count++) {
            cancellation.check();
            HttpURLConnection connection = (HttpURLConnection) URI.create(current).toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(timeout(deadline, 10_000));
            connection.setReadTimeout(timeout(deadline, 15_000));
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; Audiopile)");
            connection.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw ImportFailure.sourceUnavailable("The playlist redirect is missing.");
                    current = redirects.validate(url, URI.create(current).resolve(location).toString());
                    continue;
                }
                if (status != 200) throw responseFailure(status);
                try (InputStream input = connection.getInputStream();
                     ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[16_384];
                    for (int bytes; (bytes = input.read(buffer)) != -1;) {
                        cancellation.check();
                        timeout(deadline, 15_000);
                        if (output.size() + bytes > MAX_BYTES) {
                            throw ImportFailure.sourceUnavailable("The playlist page is too large.");
                        }
                        output.write(buffer, 0, bytes);
                    }
                    return output.toString(StandardCharsets.UTF_8.name());
                }
            } catch (ImportFailure failure) {
                throw failure;
            } catch (java.io.IOException exception) {
                ImportFailure failure = ImportFailure.classify(exception);
                throw failure.code() == ImportFailure.Code.STORAGE
                        ? ImportFailure.sourceUnavailable("The public playlist request failed.") : failure;
            } finally {
                connection.disconnect();
            }
        }
        throw ImportFailure.sourceUnavailable("The playlist redirected too many times.");
    }

    private static int timeout(long deadline, int maximum) throws java.net.SocketTimeoutException {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (remaining <= 0) throw new java.net.SocketTimeoutException("Public playlist request timed out.");
        return (int) Math.min(remaining, maximum);
    }

    private static ImportFailure responseFailure(int status) {
        ImportFailure.Code code = status == 401 ? ImportFailure.Code.AUTH_REQUIRED
                : status == 403 ? ImportFailure.Code.ACCESS_DENIED
                : status == 429 ? ImportFailure.Code.RATE_LIMITED
                : status == 408 || status >= 500 ? ImportFailure.Code.TRANSIENT
                : ImportFailure.Code.SOURCE_UNAVAILABLE;
        return new ImportFailure(code, status, "The public playlist page could not be loaded.");
    }
}
