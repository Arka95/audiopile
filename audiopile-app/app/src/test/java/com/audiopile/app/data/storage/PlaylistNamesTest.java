package com.audiopile.app.data.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.junit.Test;

public class PlaylistNamesTest {
    @Test public void trimsValidNames() throws StorageException {
        assertEquals("Road trip", PlaylistNames.validate("  Road trip "));
    }

    @Test public void rejectsBlankReservedAndHiddenNames() {
        assertThrows(StorageException.class, () -> PlaylistNames.validate("   "));
        assertThrows(StorageException.class, () -> PlaylistNames.validate("Rock/Pop"));
        assertThrows(StorageException.class, () -> PlaylistNames.validate("a:b"));
        assertThrows(StorageException.class, () -> PlaylistNames.validate(".hidden"));
        assertThrows(StorageException.class, () -> PlaylistNames.validate("x".repeat(101)));
    }
}
