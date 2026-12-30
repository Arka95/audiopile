package com.audiopile.core.interfaces;

/** Lets long-running work stop when the caller cancels it. */
@FunctionalInterface
public interface Cancellation {
    /** Throws {@link InterruptedException} when cancellation was requested. */
    void check() throws InterruptedException;
}
