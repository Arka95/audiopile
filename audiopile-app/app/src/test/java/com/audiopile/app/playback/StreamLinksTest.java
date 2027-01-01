package com.audiopile.app.playback;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Checks when a streamed song's temporary link is reused and when it is looked up again, without a network. */
public class StreamLinksTest {
    private final AtomicInteger lookups = new AtomicInteger();
    private final StreamLinks links = new StreamLinks(song -> song + "#" + lookups.incrementAndGet());

    @Test public void reusesALinkUntilTheServerRefusesIt() throws Exception {
        String first = links.link("song");
        assertEquals(first, links.link("song"));
        links.forget("song", first);
        assertEquals("song#2", links.link("song"));
    }

    @Test public void aLateRefusalKeepsTheLinkThatReplacedIt() throws Exception {
        String refused = links.link("song");
        links.forget("song", refused);
        String replacement = links.link("song");
        links.forget("song", refused);
        assertEquals(replacement, links.link("song"));
    }

    @Test public void aFailedLookupIsTriedAgain() throws Exception {
        StreamLinks failing = new StreamLinks(song -> {
            if (lookups.incrementAndGet() == 1) throw new java.io.IOException("offline");
            return "link";
        });
        assertThrows(java.io.IOException.class, () -> failing.link("song"));
        assertEquals("link", failing.link("song"));
    }
}
