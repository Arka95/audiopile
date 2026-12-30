package com.audiopile.app.playback;

import org.junit.Test;

import static org.junit.Assert.*;

/** Gesture geometry is tested without Android touch, audio hardware or real volume changes. */
public class PlaybackGestureTest {
    private PlaybackGesture gesture() {
        return new PlaybackGesture(150, 150,
                new PlaybackGesture.Geometry(300, 10, 60), new PlaybackGesture.Volume(5, 0, 15));
    }

    @Test public void leftIsPreviousAndRightIsNextOnlyBeyondTheSwipeThreshold() {
        assertEquals(PlaybackGesture.Transport.PREVIOUS, gesture().release(70, 155));
        assertEquals(PlaybackGesture.Transport.NEXT, gesture().release(230, 155));
        assertEquals(PlaybackGesture.Transport.NONE, gesture().release(195, 150));
        assertEquals(-1, gesture().volumeAt(230, 155));
    }

    @Test public void coverArtFollowsOnlyHorizontalDragsAndArmsAtTheSwipeThreshold() {
        var drag = gesture();
        assertEquals(0f, drag.horizontalOffset(155, 152), 0f);
        assertEquals(-40f, drag.horizontalOffset(110, 150), 0f);
        assertFalse(drag.pastSwipeThreshold(110, 150));
        assertTrue(drag.pastSwipeThreshold(80, 150));
        var vertical = gesture();
        vertical.volumeAt(150, 100);
        assertEquals(0f, vertical.horizontalOffset(250, 100), 0f);
    }

    @Test public void verticalDistanceControlsPreciseVolumeStepsAndSupportsReversing() {
        var drag = gesture();
        assertEquals(6, drag.volumeAt(150, 130));
        assertEquals(10, drag.volumeAt(150, 50));
        assertEquals(4, drag.volumeAt(150, 170));
        assertEquals(5, drag.volumeAt(150, 150));
        assertEquals(PlaybackGesture.Transport.NONE, drag.release(230, 150));
    }

    @Test public void clampsToVolumeBoundsAndIgnoresSmallOrFixedVolumeDrags() {
        assertEquals(15, gesture().volumeAt(150, -1000));
        assertEquals(0, gesture().volumeAt(150, 1000));
        assertEquals(-1, gesture().volumeAt(152, 154));
        var fixed = new PlaybackGesture(0, 0,
                new PlaybackGesture.Geometry(300, 10, 60), new PlaybackGesture.Volume(5, 5, 5));
        assertEquals(-1, fixed.volumeAt(0, -100));
    }

    @Test public void respectsNonzeroMinimumAndKeepsHorizontalDragsVolumeFree() {
        var drag = new PlaybackGesture(0, 0,
                new PlaybackGesture.Geometry(300, 10, 60), new PlaybackGesture.Volume(5, 2, 12));
        assertEquals(6, drag.volumeAt(0, -30));
        assertEquals(2, drag.volumeAt(0, 300));
        var horizontal = gesture();
        assertEquals(-1, horizontal.volumeAt(230, 150));
        assertEquals(-1, horizontal.volumeAt(230, 0));
        assertEquals(PlaybackGesture.Transport.NEXT, horizontal.release(230, 0));
    }
}
