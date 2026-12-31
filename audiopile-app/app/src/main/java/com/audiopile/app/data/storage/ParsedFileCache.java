package com.audiopile.app.data.storage;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Keeps the parsed content of files in memory until their size or modified time changes.
 * The files stay authoritative. Not thread-safe: the owner calls it under its own lock.
 */
final class ParsedFileCache<T> {
    /** Some drives store times in two-second steps, so a newer file could change again without a new time. */
    static final long SETTLED_MILLIS = 3_000;

    interface ILoader<T> {
        T load() throws StorageException;
    }

    private record Parsed<T>(long size, long modified, T value) {}

    private final Map<String, Parsed<T>> files = new HashMap<>();
    private final LongSupplier clock;

    ParsedFileCache(LongSupplier clock) { this.clock = clock; }

    /**
     * Returns the kept value for an unchanged file, or loads it.
     * The result is kept only when the file was last modified well before the load started.
     */
    T get(String uri, long size, long modified, ILoader<T> loader) throws StorageException {
        Parsed<T> known = files.get(uri);
        if (known != null && known.size() == size && known.modified() == modified) return known.value();
        long started = clock.getAsLong();
        T value = loader.load();
        if (isSettled(modified, started)) files.put(uri, new Parsed<>(size, modified, value));
        else files.remove(uri);
        return value;
    }

    /** Drops files that are no longer in the folder. */
    void keepOnly(Collection<String> uris) { files.keySet().retainAll(uris); }

    /** Reports whether a modified time is known and old enough to identify the content read at {@code now}. */
    static boolean isSettled(long modified, long now) {
        return modified > 0 && now - modified >= SETTLED_MILLIS;
    }
}