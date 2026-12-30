package com.audiopile.app.data.storage;

import android.content.Context;
import android.net.Uri;

import com.audiopile.app.R;

import java.io.IOException;
import java.util.concurrent.locks.Lock;

/** Runs captured-library operations under the shared configuration lock. */
public final class LibraryAccess {
    public interface IOperation<T> {
        T run() throws StorageException, IOException;
    }

    private final Context context;
    private final LibraryPreferences preferences;
    private final Lock configurationLock;

    public LibraryAccess(Context context, LibraryPreferences preferences, Lock configurationLock) {
        this.context = context.getApplicationContext();
        this.preferences = preferences;
        this.configurationLock = configurationLock;
    }

    /** Reject a stale root or busy library before running an operation and release the lock on every path. */
    public <T> T run(String capturedRoot, IOperation<T> operation) throws StorageException {
        if (!configurationLock.tryLock()) {
            throw new StorageException(context.getString(R.string.configuration_locked));
        }
        try {
            Uri current = preferences.getLibraryRoot();
            if (current == null || !current.toString().equals(capturedRoot)) {
                throw new StorageException(context.getString(R.string.playback_library_changed));
            }
            return operation.run();
        } catch (IOException | SecurityException failure) {
            throw new StorageException(context.getString(R.string.storage_error), failure);
        } finally {
            configurationLock.unlock();
        }
    }
}
