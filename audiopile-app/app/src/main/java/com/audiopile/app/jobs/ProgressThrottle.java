package com.audiopile.app.jobs;

import com.audiopile.core.model.ImportProgress;

/**
 * Decides which progress updates the import worker publishes, so parallel downloads do not flood WorkManager.
 *
 * <p>An update is dropped only when it reports a running download percentage, stays in the same stage as the last
 * published update and arrives within {@link #INTERVAL_MILLIS} of it; stage changes and updates without a percentage
 * (Track completions) always pass. Holds the last published stage and time, so callers synchronize access. Pure
 * logic with an injected clock, tested on the JVM.
 */
final class ProgressThrottle {
    /** Minimum gap between two published percentage updates of one stage. */
    static final long INTERVAL_MILLIS = 500;

    private String lastStage;
    private long lastPublishedAt;

    /** Starts as if an update for {@code initialStage} had just been seen, so the first real update is never delayed by it. */
    ProgressThrottle(String initialStage) {
        this.lastStage = initialStage;
    }

    /** Returns true and records the update when it should be published; false when it is a too-frequent percentage tick. */
    boolean admit(ImportProgress value, long nowMillis) {
        boolean tooSoon = value.percent() > 0 && value.stage().equals(lastStage)
                && nowMillis - lastPublishedAt < INTERVAL_MILLIS;
        if (tooSoon) return false;
        lastPublishedAt = nowMillis;
        lastStage = value.stage();
        return true;
    }
}
