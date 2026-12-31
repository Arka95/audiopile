package com.audiopile.core.interfaces;

import java.io.File;
import java.io.IOException;

/** A change to the tags of one audio file, made on a private copy that the library then swaps in. */
@FunctionalInterface
public interface IAudioEdit {
    /**
     * Changes the copy in place.
     *
     * @param copy a private copy with the same file extension as the original
     * @return false when nothing needed changing, so the original is left alone
     */
    boolean apply(File copy) throws IOException;
}
