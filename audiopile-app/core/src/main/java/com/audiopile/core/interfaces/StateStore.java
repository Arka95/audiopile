package com.audiopile.core.interfaces;

import java.io.IOException;
import java.util.Set;

/** Small durable key-value storage private to the application, for example Android shared preferences. */
public interface StateStore {
    /** Returns the saved text, or {@code null} when the key is absent. */
    String string(String key);

    /** Returns the saved set, or an empty set when the key is absent. */
    Set<String> strings(String key);

    boolean flag(String key);

    Editor edit();

    /** Collects changes and saves them together in {@link #commit()}. */
    interface Editor {
        Editor putString(String key, String value);

        Editor putStrings(String key, Set<String> values);

        Editor putFlag(String key, boolean value);

        Editor remove(String key);

        /** Saves every collected change at once, or throws if they could not be saved. */
        void commit() throws IOException;
    }
}
