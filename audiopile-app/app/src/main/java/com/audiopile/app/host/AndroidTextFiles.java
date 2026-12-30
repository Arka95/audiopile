package com.audiopile.app.host;

import com.audiopile.app.data.catalog.CsvCatalogStore;
import com.audiopile.core.interfaces.ITextFiles;

import java.io.IOException;

/**
 * Android implementation of {@link ITextFiles} for the {@code data} folder of the library.
 *
 * <p>Responsible only for adapting the existing Storage Access Framework text access
 * ({@link com.audiopile.app.data.storage.LibraryFiles#csvFiles()}) to core's contract. The delegate already reads a
 * missing file as an empty string and replaces files by staging a new document and renaming it over the old one
 * (restoring the previous document if a replacement was interrupted), so no half-written file is ever visible.
 * Blocking provider I/O: call from worker threads only.
 */
public final class AndroidTextFiles implements ITextFiles {
    private final CsvCatalogStore.Files delegate;

    /** Wraps the file view of the {@code data} folder; nothing is read or created until the first call. */
    public AndroidTextFiles(CsvCatalogStore.Files delegate) {
        this.delegate = delegate;
    }

    /** Reads the UTF-8 file through the provider; a missing file gives an empty string. */
    @Override public String read(String name) throws IOException {
        return delegate.read(name);
    }

    /** Replaces the file atomically through the delegate's stage-then-rename write, creating it when missing. */
    @Override public void write(String name, String text) throws IOException {
        delegate.write(name, text);
    }
}
