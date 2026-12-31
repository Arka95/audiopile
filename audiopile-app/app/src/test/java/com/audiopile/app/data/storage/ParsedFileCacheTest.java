package com.audiopile.app.data.storage;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

/** Checks when a parsed playlist file is read again, using a fixed clock and fake content. */
public class ParsedFileCacheTest {
    private static final long NOW = 1_000_000;
    private final ParsedFileCache<String> cache = new ParsedFileCache<>(() -> NOW);
    private int loads;

    @Test public void readsAgainOnlyWhenSizeOrTimeChanges() throws Exception {
        assertEquals("read 1", get("a", 10, 500));
        assertEquals("read 1", get("a", 10, 500));
        assertEquals("read 2", get("a", 11, 500));
        assertEquals("read 3", get("a", 11, 600));
    }

    @Test public void recentOrUnknownTimesAreNeverTrusted() throws Exception {
        get("recent", 10, NOW - 1);
        assertEquals("read 2", get("recent", 10, NOW - 1));
        get("unknown", 10, 0);
        assertEquals("read 4", get("unknown", 10, 0));
    }

    @Test public void failedReadKeepsNothingAndRemovedFilesAreDropped() throws Exception {
        assertThrows(StorageException.class, () -> cache.get("a", 10, 500, () -> {
            throw new StorageException("unreadable");
        }));
        assertEquals("read 1", get("a", 10, 500));
        cache.keepOnly(List.of("b"));
        assertEquals("read 2", get("a", 10, 500));
    }

    private String get(String uri, long size, long modified) throws StorageException {
        return cache.get(uri, size, modified, () -> "read " + ++loads);
    }
}