package com.audiopile.core.interfaces;

import java.io.IOException;

/** Reads and writes small named UTF-8 text files, such as the portable playlist CSV pair. */
public interface ITextFiles {
    /** Returns the file text, or an empty string when the file does not exist. */
    String read(String name) throws IOException;

    /** Replaces the file as one unit so readers never see half-written text. */
    void write(String name, String text) throws IOException;
}
