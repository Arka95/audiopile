package com.audiopile.core;

import com.audiopile.core.importing.IPlaylistImporter;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;

/**
 * The opened resources of one import run: the Store, the provider importer, the downloader factory and the
 * library, plus the extra resource (the downloader factory's native engines) that must close before the Store.
 * Closing releases them in that order. Used by every import job so the real wiring is built in one place and
 * tests can supply fakes.
 */
record RunWiring(IPlaylistStore store, IPlaylistImporter importer, IAudioDownloaderFactory downloaders,
        IImportLibrary library, AutoCloseable resources) implements AutoCloseable {

    /** Opens a {@link RunWiring}; implementations may block on I/O. */
    @FunctionalInterface
    interface IFactory {
        /** Opens the resources of one run, timing the Store opening under {@code metrics}. */
        RunWiring open(ICancellation cancellation, ImportMetrics metrics) throws Exception;
    }

    /** Closes the extra resources first and the Store afterwards, even when closing the resources fails. */
    @Override public void close() throws Exception {
        try {
            resources.close();
        } finally {
            store.close();
        }
    }
}
