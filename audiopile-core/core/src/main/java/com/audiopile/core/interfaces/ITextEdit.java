package com.audiopile.core.interfaces;

import java.io.IOException;
/** A change to the text of one file; returning the same text means the file needs no write. */
@FunctionalInterface
public interface ITextEdit {
    /** Returns the new text for the current {@code text}; an exception leaves the file as it was. */
    String apply(String text) throws IOException;
}
