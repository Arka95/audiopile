package com.audiopile.cli;

import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.store.PlaylistStores;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Command line parsing: defaults, every option, and the errors a user can make. */
public class MainArgumentsTest {
    @Test public void defaultsApplyWhenOnlyTheRequiredOptionsAreGiven() {
        Main.Arguments arguments = Main.Arguments.parse(new String[] {"import", "https://example.test/p", "--root", "lib"});

        assertEquals("https://example.test/p", arguments.url());
        assertEquals(PlaylistStores.Backend.SQLITE, arguments.backend());
        assertEquals(AudioFormat.M4A, arguments.format());
        assertEquals(3, arguments.parallel());
        assertFalse(arguments.coverArt());
        assertFalse(arguments.retryOnly());
        assertFalse(arguments.verbose());
    }

    @Test public void everyOptionIsRead() {
        Main.Arguments arguments = Main.Arguments.parse(new String[] {"import", "u", "--root", "lib",
                "--backend", "csv", "--format", "webm", "--bitrate", "128", "--parallel", "5",
                "--cover-art", "--retry-only", "--verbose", "--state-dir", "state"});

        assertEquals(PlaylistStores.Backend.CSV, arguments.backend());
        assertEquals(AudioFormat.WEBM, arguments.format());
        assertEquals(128, arguments.bitrate());
        assertEquals(5, arguments.parallel());
        assertTrue(arguments.coverArt() && arguments.retryOnly() && arguments.verbose());
    }

    @Test public void invalidCommandLinesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Main.Arguments.parse(new String[] {"import", "u"}));
        assertThrows(IllegalArgumentException.class, () -> Main.Arguments.parse(new String[] {"download", "u", "--root", "r"}));
        assertThrows(IllegalArgumentException.class, () -> Main.Arguments.parse(new String[] {"import", "u", "--root"}));
        assertThrows(IllegalArgumentException.class,
                () -> Main.Arguments.parse(new String[] {"import", "u", "--root", "r", "--bitrate", "100"}));
        assertThrows(IllegalArgumentException.class,
                () -> Main.Arguments.parse(new String[] {"import", "u", "--root", "r", "--parallel", "many"}));
        assertThrows(IllegalArgumentException.class,
                () -> Main.Arguments.parse(new String[] {"import", "u", "--root", "r", "--bogus"}));
    }
}
