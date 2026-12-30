package com.audiopile.app.host;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.audiopile.core.interfaces.IBrowserSession;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/**
 * Android implementation of {@link IBrowserSession}: one off-screen {@link WebView} for pages that only render with
 * scripts (Amazon Music playlists).
 *
 * <p>Responsible for the browser's whole lifetime. Every WebView call runs on the Android main looper, because the
 * WebView is bound to it, while the calling import thread blocks until the call has finished, so core sees plain
 * blocking methods; calling from the main thread is rejected. The navigation allow-list is enforced on each
 * main-frame navigation, redirects included: a rejected navigation is stopped and its address is reported through
 * {@link #url()} with {@link #loaded()} true, so the caller can see it left the allowed site. Page load errors and
 * renderer loss are reported as {@link IOException} from {@link #loaded()}. {@link #close()} destroys the WebView and
 * fails any script still waiting for a result. The WebView cookie jar is process-wide, so sessions share cookies.
 */
final class WebViewBrowserSession implements IBrowserSession {
    private static final long MAIN_CALL_TIMEOUT_MS = 30_000;
    private static final long SCRIPT_TIMEOUT_MS = 30_000;
    private static final long CLOSE_TIMEOUT_MS = 2_000;
    private static final int VIEWPORT_WIDTH = 1280;
    private static final int VIEWPORT_HEIGHT = 1920;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Predicate<String> navigationAllowed;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Set<CompletableFuture<String>> pendingScripts = ConcurrentHashMap.newKeySet();
    private WebView web; // touched only on the main looper
    private volatile boolean loaded;
    private volatile String currentUrl = "";
    private volatile String blockedUrl;
    private volatile String failure;

    private WebViewBrowserSession(Predicate<String> navigationAllowed) {
        this.navigationAllowed = navigationAllowed;
    }

    /**
     * Creates the session and its WebView on the main looper, blocking the calling worker until it is ready.
     * If the WebView cannot be created (for example, no WebView provider is installed) the half-built session is
     * closed and the failure is raised as an {@link IOException}.
     */
    static WebViewBrowserSession open(Context context, Predicate<String> navigationAllowed) throws IOException {
        WebViewBrowserSession session = new WebViewBrowserSession(navigationAllowed);
        try {
            session.onMain(() -> {
                session.createWebView(context);
                return null;
            });
        } catch (IOException | RuntimeException opening) {
            session.close();
            throw opening;
        }
        return session;
    }

    /** Rejects addresses the allow-list refuses, then starts the load on the main looper without waiting for it to finish. */
    @Override public void load(String url) throws IOException {
        if (!navigationAllowed.test(url)) {
            throw new IOException("Navigation to this address is not allowed.");
        }
        onMain(() -> {
            loaded = false;
            requireWebView().loadUrl(url);
            return null;
        });
    }

    /** The address last reported by the WebView, or the rejected address when a navigation was blocked; read without touching the main looper. */
    @Override public String url() {
        String blocked = blockedUrl;
        return blocked != null ? blocked : currentUrl;
    }

    /** True once the page finished loading (or a navigation was blocked); throws when the page failed to load or the renderer stopped. */
    @Override public boolean loaded() throws IOException {
        String problem = failure;
        if (problem != null) throw new IOException(problem);
        return loaded;
    }

    /**
     * Runs the script on the main looper and waits for the WebView's callback. The result is the raw JSON text the
     * WebView produces (a string result arrives JSON-quoted). Closing the session or waiting more than the script
     * timeout ends the wait with an {@link IOException}.
     */
    @Override public String evaluate(String script) throws IOException {
        CompletableFuture<String> result = new CompletableFuture<>();
        pendingScripts.add(result);
        try {
            onMain(() -> {
                requireWebView().evaluateJavascript(script, result::complete);
                return null;
            });
            return await(result, SCRIPT_TIMEOUT_MS);
        } finally {
            pendingScripts.remove(result);
        }
    }

    /**
     * Destroys the WebView on the main looper and waits briefly for it, so the browser is released before the import
     * continues; if the main looper is busy the destruction still happens later. Safe to call repeatedly and never throws.
     */
    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            dispose();
            return;
        }
        FutureTask<Void> disposal = new FutureTask<>(this::dispose, null);
        if (!main.post(disposal)) return;
        try {
            disposal.get(CLOSE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
            // The disposal stays queued on the main looper and still runs.
        }
    }

    /**
     * Builds the WebView on the main looper: scripts and DOM storage on, file and content access off, no pop-ups,
     * mixed content blocked, and a desktop user agent and 1280x1920 layout so playlist rows are rendered instead of
     * an app-install page. The client below enforces the navigation allow-list.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private void createWebView(Context context) {
        WebView browser = new WebView(context);
        web = browser;
        WebSettings settings = browser.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setSupportMultipleWindows(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUserAgentString(settings.getUserAgentString()
                .replaceAll("\\(Linux;[^)]*\\)", "(X11; Linux x86_64)")
                .replace(" Version/4.0", "").replace(" Mobile", ""));
        browser.measure(View.MeasureSpec.makeMeasureSpec(VIEWPORT_WIDTH, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(VIEWPORT_HEIGHT, View.MeasureSpec.EXACTLY));
        browser.layout(0, 0, VIEWPORT_WIDTH, VIEWPORT_HEIGHT);
        browser.setWebViewClient(new GuardedClient());
    }

    /** Returns the live WebView or fails when the session was closed; main looper only. */
    private WebView requireWebView() throws IOException {
        WebView browser = web;
        if (closed.get() || browser == null) throw new IOException("The browser session is closed.");
        return browser;
    }

    /**
     * Runs the action on the main looper and returns its result, blocking the caller. The main thread itself is
     * rejected because it cannot wait for its own looper. An interrupt keeps the interrupt flag set so the import's
     * cancellation check still sees it.
     */
    private <T> T onMain(Callable<T> action) throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Use the browser from a background thread.");
        }
        if (closed.get()) throw new IOException("The browser session is closed.");
        FutureTask<T> task = new FutureTask<>(action);
        if (!main.post(task)) throw new IOException("The browser thread is unavailable.");
        return await(task, MAIN_CALL_TIMEOUT_MS);
    }

    /** Waits for the future up to the timeout, mapping interruption, timeout and failure of the awaited work to {@link IOException}. */
    private static <T> T await(Future<T> future, long timeoutMillis) throws IOException {
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            future.cancel(false);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting for the browser.");
        } catch (TimeoutException timeout) {
            future.cancel(false);
            throw new IOException("The browser did not respond in time.", timeout);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException("The browser failed.", cause);
        }
    }

    /**
     * Releases the WebView on the main looper: waiting scripts fail at once, loading stops and the client is replaced
     * so no callback reaches this session, then the WebView is destroyed. Each step tolerates a renderer that already died.
     */
    private void dispose() {
        for (CompletableFuture<String> script : pendingScripts) {
            script.completeExceptionally(new IOException("The browser session was closed."));
        }
        WebView browser = web;
        web = null;
        if (browser == null) return;
        try {
            browser.stopLoading();
            browser.setWebViewClient(new WebViewClient());
            browser.removeAllViews();
        } catch (RuntimeException ignored) {
            // A failed renderer may reject further browser operations.
        } finally {
            try {
                browser.destroy();
            } catch (RuntimeException ignored) {
                // The session is closed either way.
            }
        }
    }

    /** Records a rejected navigation: its address becomes the page address and loading counts as finished, so the caller reacts to it. */
    private void block(String url) {
        blockedUrl = url;
        loaded = true;
    }

    /** WebView callbacks (main looper): enforce the allow-list on main-frame navigations and record load progress and failures. */
    private final class GuardedClient extends WebViewClient {
        /** Blocks a main-frame navigation (a link or redirect) whose address the allow-list rejects; sub-resources are not filtered. */
        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (!request.isForMainFrame()) return false;
            String target = request.getUrl().toString();
            boolean allowed = navigationAllowed.test(target);
            if (!allowed) block(target);
            return !allowed;
        }

        /** Marks the page as loading and records its address; a start that the allow-list rejects is blocked and stopped. */
        @Override public void onPageStarted(WebView view, String url, Bitmap favicon) {
            loaded = false;
            currentUrl = url;
            if (!navigationAllowed.test(url)) {
                block(url);
                view.stopLoading();
            }
        }

        @Override public void onPageFinished(WebView view, String url) {
            currentUrl = url;
            loaded = true;
        }

        /** Only a failure of the main page matters; failed sub-resources are normal on busy pages. */
        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) failure = "The page could not be loaded.";
        }

        /** Returns true to say the renderer loss was handled, so the app is not killed with it. */
        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            failure = "The browser renderer stopped.";
            return true;
        }
    }
}
