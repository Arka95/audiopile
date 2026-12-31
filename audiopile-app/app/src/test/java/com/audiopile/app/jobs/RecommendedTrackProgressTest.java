package com.audiopile.app.jobs;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Checks progress publication is bounded while still exposing new transfer attempts and completion. */
public class RecommendedTrackProgressTest {
    @Test public void coalescesRepeatedChunksButPreservesResetsAndCompletion() {
        List<Integer> published = new ArrayList<>();
        var progress = new RecommendedTrackProgress(published::add);
        for (int percent : new int[]{-1, -2, 0, 0, 42, 42, 0, 99, 100, 110}) progress.accept(percent);
        assertEquals(List.of(-1, 0, 42, 0, 99, 100), published);
    }
}
