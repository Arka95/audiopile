package com.audiopile.core.interfaces;

import java.io.Closeable;
import java.io.IOException;
import java.util.function.Predicate;

/**
 * One isolated web browser page, supplied by the host platform.
 *
 * <p>Amazon Music playlists are built by scripts in the page, so they can only be read from a real
 * browser. The host implements this with a WebView on Android or a headless browser on desktop.
 * All calls block the calling thread and must not be made from a UI thread.
 */
public interface IBrowserSession extends Closeable {
    /** Opens browser sessions that refuse to navigate to any address the predicate rejects. */
    interface IFactory {
        IBrowserSession open(Predicate<String> navigationAllowed) throws IOException;
    }

    /** Starts loading the page and returns without waiting for it. */
    void load(String url) throws IOException;

    /** Address of the page currently shown. */
    String url();

    /**
     * Whether the current page has finished loading.
     *
     * @throws IOException if the page failed to load or the browser stopped working
     */
    boolean loaded() throws IOException;

    /** Runs a script in the loaded page and returns its result as JSON text. */
    String evaluate(String script) throws IOException;

    @Override void close();
}
