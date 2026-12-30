package com.audiopile.app.host;

import android.content.SharedPreferences;

import com.audiopile.core.interfaces.IStateStore;

import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Android implementation of {@link IStateStore} over a {@link SharedPreferences} file.
 *
 * <p>Responsible for mapping core's small saved state onto native preference types (text as string, sets as
 * string sets, flags as booleans) under the exact keys core chooses, so the values an existing install already
 * wrote through the old portable-export record stay readable. Reads are served from the in-memory preferences and
 * are safe from any thread. A commit is written synchronously and, if the write fails, the previous values are put
 * back so readers never keep a change that was not saved.
 */
public final class SharedPreferencesStateStore implements IStateStore {
    private final SharedPreferences preferences;

    /** Wraps the preference file; the caller keeps ownership and passes the same file name the old app code used. */
    public SharedPreferencesStateStore(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    /** Reads a string; a key that holds another type (a corrupt or older file) counts as absent instead of failing the import. */
    @Override public String string(String key) {
        try {
            return preferences.getString(key, null);
        } catch (ClassCastException differentType) {
            return null;
        }
    }

    /** Returns a private copy of the saved string set, because the set the platform hands out must never be modified; absent or mistyped keys give an empty set. */
    @Override public Set<String> strings(String key) {
        try {
            Set<String> saved = preferences.getStringSet(key, null);
            return saved == null ? new LinkedHashSet<>() : new LinkedHashSet<>(saved);
        } catch (ClassCastException differentType) {
            return new LinkedHashSet<>();
        }
    }

    /** Reads a flag; absent or mistyped keys count as false. */
    @Override public boolean flag(String key) {
        try {
            return preferences.getBoolean(key, false);
        } catch (ClassCastException differentType) {
            return false;
        }
    }

    /** Starts a batch of changes that stays invisible to readers until {@link IEditor#commit()}. */
    @Override public IEditor edit() {
        return new Editor();
    }

    /** One batch of changes: the platform editor collects them, and the touched keys are remembered so a failed write can be undone. */
    private final class Editor implements IEditor {
        private final SharedPreferences.Editor pending = preferences.edit();
        private final Set<String> touched = new HashSet<>();

        @Override public IEditor putString(String key, String value) {
            touched.add(key);
            pending.putString(key, value);
            return this;
        }

        /** Stores a copy of the set, because the platform keeps the reference it is given. */
        @Override public IEditor putStrings(String key, Set<String> values) {
            touched.add(key);
            pending.putStringSet(key, new HashSet<>(values));
            return this;
        }

        @Override public IEditor putFlag(String key, boolean value) {
            touched.add(key);
            pending.putBoolean(key, value);
            return this;
        }

        /** A preference key holds one value of one type, so removing the key removes the text, set and flag at once. */
        @Override public IEditor remove(String key) {
            touched.add(key);
            pending.remove(key);
            return this;
        }

        /**
         * Writes every change with one synchronous commit. The platform updates its in-memory copy even when the disk
         * write fails, so on failure the values captured beforehand are restored before the error is raised.
         */
        @Override public void commit() throws IOException {
            Map<String, ?> before = preferences.getAll();
            if (pending.commit()) return;
            restore(before);
            throw new IOException("The saved state could not be written.");
        }

        /**
         * Puts the touched keys back to the captured values (or removes them when they were absent), applied in the
         * background because the disk is already failing. Only string, string-set and flag values are restored,
         * the three types this store writes.
         */
        private void restore(Map<String, ?> before) {
            SharedPreferences.Editor undo = preferences.edit();
            for (String key : touched) {
                Object previous = before.get(key);
                if (previous instanceof String text) {
                    undo.putString(key, text);
                } else if (previous instanceof Boolean flag) {
                    undo.putBoolean(key, flag);
                } else if (previous instanceof Set<?> items) {
                    Set<String> copy = new HashSet<>();
                    for (Object item : items) copy.add((String) item);
                    undo.putStringSet(key, copy);
                } else {
                    undo.remove(key);
                }
            }
            undo.apply();
        }
    }
}
