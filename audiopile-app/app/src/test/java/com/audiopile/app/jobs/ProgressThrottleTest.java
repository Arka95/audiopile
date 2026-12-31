package com.audiopile.app.jobs;

import com.audiopile.core.model.ImportProgress;

import org.junit.Test;

import static org.junit.Assert.*;

/** Percentage ticks are rate limited per stage while stage changes and Track completions always pass. */
public class ProgressThrottleTest {
    @Test public void percentageTicksInTheSameStageWithinHalfASecondAreDropped() {
        ProgressThrottle throttle = new ProgressThrottle("reading_playlist");

        assertTrue(throttle.admit(progress("downloading", 0), 10_000));
        assertTrue(throttle.admit(progress("downloading", 10), 10_100) == false);
        assertTrue(throttle.admit(progress("downloading", 10), 10_100 + 300) == false);
        assertTrue(throttle.admit(progress("downloading", 10), 10_500));
    }

    @Test public void completionsAndStageChangesAreNeverDropped() {
        ProgressThrottle throttle = new ProgressThrottle("reading_playlist");

        assertTrue(throttle.admit(progress("downloading", 40), 10_000));
        assertTrue(throttle.admit(progress("downloading", 0), 10_001));
        assertTrue(throttle.admit(progress("updating_playlists", 50), 10_002));
    }

    @Test public void aDroppedTickDoesNotExtendTheWait() {
        ProgressThrottle throttle = new ProgressThrottle("x");

        assertTrue(throttle.admit(progress("downloading", 5), 20_000));
        assertFalse(throttle.admit(progress("downloading", 6), 20_300));
        assertTrue(throttle.admit(progress("downloading", 7), 20_500));
    }

    private static ImportProgress progress(String stage, int percent) {
        return new ImportProgress(stage, "Mix", 3, 0, 0, 0, 0, "Song", 1, percent);
    }
}
