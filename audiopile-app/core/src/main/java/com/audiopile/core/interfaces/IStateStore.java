package com.audiopile.core.interfaces;

import java.io.IOException;
import java.util.Set;

/** Small durable key-value storage private to the application, for example Android shared preferences. */
public interface IStateStore {
    /** Returns the saved text, or {@code null} when the key is absent. */
    String string(String key);

    /** Returns the saved set, or an empty set when the key is absent. */
    Set<String> strings(String key);

    boolean flag(String key);

    IEditor edit();

    /** Collects changes and saves them together in {@link #commit()}. */
    interface IEditor {
        IEditor putString(String key, String value);

        IEditor putStrings(String key, Set<String> values);

        IEditor putFlag(String key, boolean value);

        IEditor remove(String key);

        /** Saves every collected change at once, or throws if they could not be saved. */
        void commit() throws IOException;
    }
}
