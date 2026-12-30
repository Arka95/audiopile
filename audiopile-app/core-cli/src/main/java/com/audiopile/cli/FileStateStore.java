package com.audiopile.cli;

import com.audiopile.core.interfaces.IStateStore;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;

/**
 * Command-line implementation of {@link IStateStore}: small app state kept in one {@code .properties} file.
 *
 * <p>Responsible for loading the file once, serving reads from memory, and persisting each editor commit by
 * writing a full copy to a {@code .part} sibling and moving it over the original. All access is
 * synchronized on this instance. Sets are stored as JSON arrays under a {@code set:} key prefix so they
 * cannot collide with plain string or flag keys.
 */
final class FileStateStore implements IStateStore {
    private static final String SET_PREFIX = "set:";
    private final Path file;
    private final Properties values = new Properties();

    /** Loads the properties file into memory if it exists; a missing file simply means empty state. */
    FileStateStore(Path file) throws IOException {
        this.file = file;
        if (Files.isRegularFile(file)) {
            try (InputStream input = Files.newInputStream(file)) {
                values.load(input);
            }
        }
    }

    @Override public synchronized String string(String key) {
        return values.getProperty(key);
    }

    /** Decodes the JSON array stored under {@code set:<key>} in insertion order; absent or corrupt data gives an empty set rather than an error. */
    @Override public synchronized Set<String> strings(String key) {
        String saved = values.getProperty(SET_PREFIX + key);
        Set<String> result = new LinkedHashSet<>();
        if (saved == null) return result;
        try {
            JSONArray array = new JSONArray(saved);
            for (int index = 0; index < array.length(); index++) result.add(array.getString(index));
        } catch (JSONException invalid) {
            return new LinkedHashSet<>();
        }
        return result;
    }

    @Override public synchronized boolean flag(String key) {
        return Boolean.parseBoolean(values.getProperty(key));
    }

    /** Returns an editor that buffers changes in a map and writes them all in one {@link #save} on commit; {@code remove} clears both the string and set keys. */
    @Override public IEditor edit() {
        return new IEditor() {
            private final Map<String, String> changes = new HashMap<>();

            @Override public IEditor putString(String key, String value) {
                changes.put(key, value);
                return this;
            }

            @Override public IEditor putStrings(String key, Set<String> values) {
                changes.put(SET_PREFIX + key, new JSONArray(values).toString());
                return this;
            }

            @Override public IEditor putFlag(String key, boolean value) {
                changes.put(key, Boolean.toString(value));
                return this;
            }

            @Override public IEditor remove(String key) {
                changes.put(key, null);
                changes.put(SET_PREFIX + key, null);
                return this;
            }

            @Override public void commit() throws IOException {
                save(changes);
            }
        };
    }

    /**
     * Applies the buffered changes (null value = remove) to a copy, writes the copy to {@code <file>.part} and
     * moves it over the real file, and only then replaces the in-memory values, so a failed write leaves both
     * the file and the readers' view unchanged.
     */
    private synchronized void save(Map<String, String> changes) throws IOException {
        Properties updated = new Properties();
        updated.putAll(values);
        changes.forEach((key, value) -> {
            if (value == null) updated.remove(key); else updated.setProperty(key, value);
        });
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path staged = file.resolveSibling(file.getFileName() + ".part");
        try (OutputStream output = Files.newOutputStream(staged)) {
            updated.store(output, null);
        }
        Files.move(staged, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        values.clear();
        values.putAll(updated);
    }
}
