package com.audiopile.core.interfaces;

import com.audiopile.core.model.ImportProgress;

/**
 * Receives progress snapshots while a playlist is imported.
 *
 * <p>Implemented by the host (a console printer, a UI view model). {@code update} is called from import
 * worker threads, possibly concurrently, so implementations must be thread-safe, return quickly and not
 * block the importing thread.
 */
public interface IProgressListener {
    /** Called each time the stage or the completed count changes; {@code progress} is an immutable snapshot. May repeat the previous values, so implementations that print should drop duplicates. */
    void update(ImportProgress progress);
}
