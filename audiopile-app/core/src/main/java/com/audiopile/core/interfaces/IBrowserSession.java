package com.audiopile.core.interfaces;

import java.io.Closeable;
import java.io.IOException;
import java.util.function.Predicate;

/**
 * One isolated web browser page, supplied by the host platform.
 *
 * <p>Amazon Music playlists are built by scripts in the page, so they can only be read from a real
 * browser. The host implements this with an embedded or headless browser.
 * All calls block the calling thread and must not be made from a UI thread. A session is used by one
 * import thread at a time; the host guarantees each opened session is independent (own cookies and page)
 * and that {@link #close()} releases the browser even if a page is still loading.
 */
public interface IBrowserSession extends Closeable {
    /**
     * Opens browser sessions that refuse to navigate to any address the predicate rejects.
     * The host must enforce the predicate on every navigation, including redirects, so a page cannot lead
     * the session away from the provider's site.
     */
    interface IFactory {
        /**
         * Opens a new empty session.
         *
         * @param navigationAllowed tested with each target address before it loads
         * @throws IOException if the browser cannot be started
         */
        IBrowserSession open(Predicate<String> navigationAllowed) throws IOException;
    }

    /** Starts loading the page and returns without waiting; poll {@link #loaded()} for completion. Fails if the address is rejected by the factory's predicate. */
    void load(String url) throws IOException;

    /** Address of the page currently shown, which may differ from the requested one after redirects. */
    String url();

    /**
     * Whether the current page has finished loading.
     *
     * @throws IOException if the page failed to load or the browser stopped working
     */
    boolean loaded() throws IOException;

    /**
     * Runs a script in the loaded page and returns its result as JSON text.
     *
     * @throws IOException if the script fails or the browser stopped working
     */
    String evaluate(String script) throws IOException;

    /** Closes the page and releases the browser; never throws. */
    @Override void close();
}
