package com.audiopile.core.importing;

import com.audiopile.core.model.AudioCandidate;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

/** Checks which results of a typed song search are shown first, without a network. */
public class AudioMatcherSearchTest {
    @Test public void otherVersionsAndLongUploadsMoveAfterSongsInTheOriginalOrder() {
        var found = List.of(result("Yellow (Live)", 260), result("Yellow 1 Hour Loop", 3600),
                result("Yellow", 266), result("Yellow Lyrics", 267));
        assertEquals(List.of("Yellow", "Yellow Lyrics", "Yellow (Live)"), titles("yellow coldplay", found, 3));
    }

    @Test public void aVersionTheUserTypedKeepsItsPlace() {
        var found = List.of(result("Yellow (Live)", 260), result("Yellow", 266));
        assertEquals(List.of("Yellow (Live)", "Yellow"), titles("yellow live", found, 5));
    }

    @Test public void broadcastsWithoutADurationAreDropped() {
        assertEquals(List.of("Yellow"), titles("yellow",
                List.of(result("Yellow radio", 0), result("Yellow", 266)), 5));
    }

    private static List<String> titles(String text, List<AudioCandidate> found, int limit) {
        return AudioMatcher.songsFirst(text, found, limit).stream().map(AudioCandidate::title).toList();
    }

    private static AudioCandidate result(String title, int seconds) {
        return new AudioCandidate("https://www.youtube.com/watch?v=abcdefghijk", title, "Coldplay", seconds, "");
    }
}
