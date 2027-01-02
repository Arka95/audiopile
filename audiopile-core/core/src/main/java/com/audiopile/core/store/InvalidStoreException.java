package com.audiopile.core.store;

import java.io.IOException;

/**
 * Signals that the Store's CSV files were read but their content is not valid.
 *
 * <p>Raised by {@link CsvPlaylistStore} for malformed CSV, a blank playlist URL, or a Track without a playlist or with
 * a duplicate key. It is an {@link IOException} so ordinary handlers still catch it, yet callers can tell a file the
 * user must repair from a file that could not be read at all.
 */
public final class InvalidStoreException extends IOException {
    /** Wraps the parse failure; the message is fixed text, the cause keeps the detail for diagnostics. */
    InvalidStoreException(IOException cause) {
        super("The playlist store contains invalid CSV data.", cause);
    }
}
