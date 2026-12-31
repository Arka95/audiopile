package com.audiopile.app.host;

import android.content.Context;

import com.audiopile.core.interfaces.IBrowserSession;

import java.io.IOException;
import java.util.function.Predicate;

/**
 * Android implementation of {@link IBrowserSession.IFactory}: opens one off-screen WebView session per request.
 *
 * <p>Responsible for holding the application context and handing each import a new, independent
 * {@link WebViewBrowserSession} (own WebView and page; the WebView cookie jar is process-wide). Must be called from a
 * worker thread because opening waits for the main looper.
 */
public final class WebViewBrowserSessionFactory implements IBrowserSession.IFactory {
    private final Context context;

    /** Keeps the application context, which outlives any activity, so a WebView never pins one. */
    public WebViewBrowserSessionFactory(Context context) {
        this.context = context.getApplicationContext();
    }

    /** Creates a new session that refuses navigation to any address the predicate rejects; an {@link IOException} means no WebView could be started. */
    @Override public IBrowserSession open(Predicate<String> navigationAllowed) throws IOException {
        return WebViewBrowserSession.open(context, navigationAllowed);
    }
}
