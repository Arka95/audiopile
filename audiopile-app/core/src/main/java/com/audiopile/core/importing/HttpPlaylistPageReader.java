package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
/**
 * {@code IPlaylistPageReader} implementation over {@code HttpURLConnection}. It fetches a public
 * page with bounded size (8 MiB), a total deadline and a small redirect limit, and delegates the
 * decision whether each redirect target is acceptable to a provider-supplied {@code IRedirectPolicy}.
 * Connections and streams are always closed, and every failure is reported as an {@code ImportFailure}.
 */
public final class HttpPlaylistPageReader implements IPlaylistPageReader {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private final IRedirectPolicy redirects;

    @FunctionalInterface public interface IRedirectPolicy {
        /** Returns the accepted URL for {@code target} (starting from the {@code original} URL), or throws if it is not allowed. */
        String validate(String original, String target) throws Exception;
    }

    /** Creates a reader that applies the given provider redirect policy to the start URL and every redirect. */
    public HttpPlaylistPageReader(IRedirectPolicy redirects) {
        this.redirects = redirects;
    }

    /**
     * Reads the page body as UTF-8, following at most three redirects manually so each hop passes
     * the redirect policy. A single 60 second deadline is shared by all hops (each connect/read
     * timeout is the lesser of its cap and the time left), cancellation is checked between hops and
     * reads, and the response is rejected once it exceeds {@code MAX_BYTES}. The connection is
     * disconnected on every outcome, and I/O errors are classified into {@code ImportFailure}s.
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

    /**
     * Returns the socket timeout to use now: the smaller of {@code maximum} and the time left before
     * the shared deadline, or throws SocketTimeoutException once the deadline has passed.
     */
    private static int timeout(long deadline, int maximum) throws java.net.SocketTimeoutException {
        long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
        if (remaining <= 0) throw new java.net.SocketTimeoutException("Public playlist request timed out.");
        return (int) Math.min(remaining, maximum);
    }

    /**
     * Maps a non-200 HTTP status to a failure code: 401 auth required, 403 access denied, 429 rate
     * limited, 408 and 5xx transient (retryable), anything else source unavailable.
     */
    private static ImportFailure responseFailure(int status) {
        ImportFailure.Code code = status == 401 ? ImportFailure.Code.AUTH_REQUIRED
                : status == 403 ? ImportFailure.Code.ACCESS_DENIED
                : status == 429 ? ImportFailure.Code.RATE_LIMITED
                : status == 408 || status >= 500 ? ImportFailure.Code.TRANSIENT
                : ImportFailure.Code.SOURCE_UNAVAILABLE;
        return new ImportFailure(code, status, "The public playlist page could not be loaded.");
    }
}
