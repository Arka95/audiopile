package com.audiopile.core.enrichment;

/** Reads how long a library audio plays, supplied by the host. Asked only for audio that needs a lookup. */
@FunctionalInterface
public interface IAudioDurations {
    /** Returns the length in milliseconds, or 0 when it is unknown. */
    long millis(String audioPath);
}
