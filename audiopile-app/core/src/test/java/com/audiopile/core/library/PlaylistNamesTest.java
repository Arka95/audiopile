package com.audiopile.core.library;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
public class PlaylistNamesTest {
    @Test public void trimsValidNames() throws LibraryException {
        assertEquals("Road trip", PlaylistNames.validate("  Road trip "));
    }

    @Test public void rejectsBlankReservedAndHiddenNames() {
        assertThrows(LibraryException.class, () -> PlaylistNames.validate("   "));
        assertThrows(LibraryException.class, () -> PlaylistNames.validate("Rock/Pop"));
        assertThrows(LibraryException.class, () -> PlaylistNames.validate("a:b"));
        assertThrows(LibraryException.class, () -> PlaylistNames.validate(".hidden"));
        assertThrows(LibraryException.class, () -> PlaylistNames.validate("x".repeat(101)));
    }
}
