package com.audiopile.core.interfaces;

import java.io.IOException;
import java.util.Set;

/**
 * Small durable key-value storage private to the application, provided by the host.
 *
 * <p>Holds settings and bookkeeping such as export markers. Implemented by each host (the command-line
 * host uses a properties file). Reads must be cheap and safe from any thread; changes are made through
 * {@link #edit()} and become visible to readers only after {@link IEditor#commit()} succeeds.
 */
public interface IStateStore {
    /** Returns the saved text, or {@code null} when the key is absent. */
    String string(String key);

    /** Returns the saved set, or an empty set when the key is absent. */
    Set<String> strings(String key);

    /** Returns the saved flag, or false when the key is absent. */
    boolean flag(String key);

    /** Starts a batch of changes; nothing is saved until {@link IEditor#commit()}, and an editor that is never committed has no effect. */
    IEditor edit();

    /** Collects changes and saves them together in {@link #commit()}. */
    interface IEditor {
        /** Records the text for the key; returns this editor so calls chain. */
        IEditor putString(String key, String value);

        /** Records the set for the key; returns this editor so calls chain. */
        IEditor putStrings(String key, Set<String> values);

        /** Records the flag for the key; returns this editor so calls chain. */
        IEditor putFlag(String key, boolean value);

        /** Records removal of the key under every type (text, set and flag); returns this editor so calls chain. */
        IEditor remove(String key);

        /**
         * Saves every collected change at once, or throws if they could not be saved.
         * The host must make this all-or-nothing: after a failure, readers still see the old values.
         */
        void commit() throws IOException;
    }
}
