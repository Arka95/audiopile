package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;
/**
 * Port for fetching the raw text of a public playlist page. Keeping it separate from the importers
 * and parsers means they contain no HTTP connection handling and can be tested with a fake reader.
 */
@FunctionalInterface
public interface IPlaylistPageReader {
    /** Returns the body of the page at {@code url}, checking cancellation while reading. */
    String read(String url, ICancellation cancellation) throws Exception;
}
