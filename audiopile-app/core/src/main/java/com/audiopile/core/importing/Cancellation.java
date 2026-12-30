package com.audiopile.core.importing;

/** Lets long-running work stop when the caller cancels it. */
@FunctionalInterface
public interface Cancellation {
    /** Throws {@link InterruptedException} when cancellation was requested. */
    void check() throws InterruptedException;
}
