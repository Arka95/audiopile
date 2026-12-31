package com.audiopile.core.interfaces;

import java.io.IOException;

/**
 * Reads and writes small named UTF-8 text files, such as the portable playlist CSV pair.
 *
 * <p>Implemented by the host through {@link ILibraryRoot#csvFiles()}. Calls block on file I/O. The host
 * must make {@code write} atomic so a crash or a concurrent reader never sees half a file.
 */
public interface ITextFiles {
    /** Returns the file text, or an empty string when the file does not exist. */
    String read(String name) throws IOException;

    /** Replaces the file as one unit so readers never see half-written text; creates it when missing. */
    void write(String name, String text) throws IOException;
}
