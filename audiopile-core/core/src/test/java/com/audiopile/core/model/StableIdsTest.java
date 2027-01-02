package com.audiopile.core.model;

import org.junit.Test;

import static org.junit.Assert.*;

/** Filename signatures and Track matching stay compatible with the Python download metadata. */
public class StableIdsTest {
    @Test public void metadataSignatureMatchesPythonJsonGoldenValue() {
        assertEquals("264475112e4c", StableIds.metadataSignature(
                new ProviderTrack("AMAZON1", "Caf\u00e9 \u266b", "Artist", "Album", 1, 120, "")));
    }

    @Test public void tracksMatchByIdFirstAndByTitleAndArtistOnlyWhenTheRequestHasNoId() {
        assertTrue(new ProviderTrack("ID", " Title ", " Artist ", "", 1, -1, "").matches(
                new ProviderTrack("", "title", "artist", "", 0, -1, "")));
        assertFalse(new ProviderTrack("OTHER", "Title", "Artist", "", 1, -1, "").matches(
                new ProviderTrack("ID", "Title", "Artist", "", 0, -1, "")));
    }
}
