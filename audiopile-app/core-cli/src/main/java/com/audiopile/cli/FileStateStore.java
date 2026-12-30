package com.audiopile.cli;

import com.audiopile.core.interfaces.StateStore;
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

/** A {@link StateStore} kept in one properties file; every commit rewrites the whole file. */
final class FileStateStore implements StateStore {
    private static final String SET_PREFIX = "set:";
    private final Path file;
    private final Properties values = new Properties();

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

    @Override public Editor edit() {
        return new Editor() {
            private final Map<String, String> changes = new HashMap<>();

            @Override public Editor putString(String key, String value) {
                changes.put(key, value);
                return this;
            }

            @Override public Editor putStrings(String key, Set<String> values) {
                changes.put(SET_PREFIX + key, new JSONArray(values).toString());
                return this;
            }

            @Override public Editor putFlag(String key, boolean value) {
                changes.put(key, Boolean.toString(value));
                return this;
            }

            @Override public Editor remove(String key) {
                changes.put(key, null);
                changes.put(SET_PREFIX + key, null);
                return this;
            }

            @Override public void commit() throws IOException {
                save(changes);
            }
        };
    }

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
