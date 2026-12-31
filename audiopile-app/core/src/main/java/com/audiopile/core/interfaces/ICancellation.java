package com.audiopile.core.interfaces;

/**
 * Lets long-running work stop when the caller cancels it.
 *
 * <p>Implemented by the host (for example from a flag set by a cancel button or Ctrl+C handler). Core code
 * calls {@code check} at safe points between steps; the implementation must be cheap, non-blocking and
 * callable from any thread.
 */
@FunctionalInterface
public interface ICancellation {
    /** Returns normally while work may continue; throws {@link InterruptedException} once cancellation was requested, and keeps doing so on later calls. */
    void check() throws InterruptedException;
}
