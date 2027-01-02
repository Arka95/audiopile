package com.audiopile.app.ui.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Checks when a dragged playlist scrolls the page and how far its row may move. */
public final class PlaylistMergeDragTest {
    @Test public void scrollsFasterTowardsAnEdgeAndOnlyInTheDraggedDirection() {
        assertEquals(0f, speed(500, 400), 0f);
        assertEquals(0.5f, speed(950, 400), 0.001f);
        assertEquals(1f, speed(1200, 400), 0f);
        assertEquals(-0.5f, speed(150, 400), 0.001f);
        assertEquals(-1f, speed(20, 400), 0f);
        assertEquals("picked up near the bottom, dragged up", 0f, speed(930, 960), 0f);
    }

    @Test public void keepsTheRowInsideTheListAndTheVisiblePage() {
        assertEquals("above the list", 0f, PlaylistMergeDrag.rowTop(-50, 80, 2000, -300, 700), 0f);
        assertEquals("below the visible page", 620f, PlaylistMergeDrag.rowTop(900, 80, 2000, -300, 700), 0f);
        assertEquals("above the visible page", 400f, PlaylistMergeDrag.rowTop(100, 80, 2000, 400, 1400), 0f);
        assertEquals("below the list", 1920f, PlaylistMergeDrag.rowTop(2100, 80, 2000, 1200, 2200), 0f);
        assertEquals(500f, PlaylistMergeDrag.rowTop(500, 80, 2000, 400, 1400), 0f);
    }

    private static float speed(float finger, float start) {
        return PlaylistMergeDrag.scrollSpeed(finger, start, 10, 100, 1000, 100);
    }
}
