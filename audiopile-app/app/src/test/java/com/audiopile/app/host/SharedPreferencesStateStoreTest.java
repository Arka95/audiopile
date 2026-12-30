package com.audiopile.app.host;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;

import com.audiopile.app.importing.ImportIds;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IStateStore;
import com.audiopile.core.store.PortableStoreExport;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Checks the state store against an in-memory SharedPreferences, including the keys earlier app versions wrote. */
public class SharedPreferencesStateStoreTest {
    private static final String ROOT_ID = "content://tree/primary%3AMusic";
    private static final String PLAYLISTS = "amazonmusic.playlists.csv";

    @Test public void coreExportWritesNativeTypesUnderTheKeysOfTheOldAppRecord() throws IOException {
        FakePreferences preferences = new FakePreferences();
        PortableStoreExport export = new PortableStoreExport(new SharedPreferencesStateStore(preferences));

        export.beginWrite(root(), PLAYLISTS, "h1");
        export.commit(root(), "p", "s", "fingerprint");

        String prefix = ImportIds.hash(ROOT_ID) + ":";
        assertEquals("p", preferences.values.get(prefix + PLAYLISTS + ":last"));
        assertEquals("s", preferences.values.get(prefix + "all_songs.partial.csv:last"));
        assertEquals("fingerprint", preferences.values.get(prefix + ":phone"));
        assertFalse(preferences.values.containsKey(prefix + PLAYLISTS + ":pending"));
    }

    @Test public void stateWrittenByTheOldAppRecordIsRecognisedAsOwnedByTheDevice() {
        FakePreferences preferences = new FakePreferences();
        String prefix = ImportIds.hash(ROOT_ID) + ":";
        preferences.values.put(prefix + PLAYLISTS + ":last", "p");
        preferences.values.put(prefix + "all_songs.partial.csv:pending", new HashSet<>(Set.of("s1", "s2")));
        PortableStoreExport export = new PortableStoreExport(new SharedPreferencesStateStore(preferences));

        assertTrue(export.ownedByDevice(root(), "p", "s2"));
        assertFalse(export.ownedByDevice(root(), "p", "other"));
    }

    @Test public void removeClearsTheKeyWhateverTypeItHolds() throws IOException {
        FakePreferences preferences = new FakePreferences();
        preferences.values.put("flag", true);
        SharedPreferencesStateStore store = new SharedPreferencesStateStore(preferences);

        store.edit().remove("flag").commit();

        assertFalse(store.flag("flag"));
        assertFalse(preferences.values.containsKey("flag"));
    }

    @Test public void editorThatIsNotCommittedChangesNothing() {
        FakePreferences preferences = new FakePreferences();
        SharedPreferencesStateStore store = new SharedPreferencesStateStore(preferences);

        store.edit().putString("a", "1").putFlag("b", true);

        assertNull(store.string("a"));
        assertFalse(store.flag("b"));
    }

    @Test public void failedCommitRestoresPreviousValuesAndThrows() throws IOException {
        FakePreferences preferences = new FakePreferences();
        SharedPreferencesStateStore store = new SharedPreferencesStateStore(preferences);
        store.edit().putString("a", "old").putStrings("set", Set.of("x")).commit();
        preferences.failNextCommit = true;

        IStateStore.IEditor editor = store.edit().putString("a", "new").remove("set").putFlag("fresh", true);

        assertThrows(IOException.class, editor::commit);
        assertEquals("old", store.string("a"));
        assertEquals(Set.of("x"), store.strings("set"));
        assertFalse(store.flag("fresh"));
    }

    @Test public void setsAreCopiedInAndOut() throws IOException {
        FakePreferences preferences = new FakePreferences();
        SharedPreferencesStateStore store = new SharedPreferencesStateStore(preferences);
        Set<String> given = new HashSet<>(Set.of("a"));

        store.edit().putStrings("k", given).commit();
        given.add("later");
        store.strings("k").add("mutated");

        assertEquals(Set.of("a"), store.strings("k"));
    }

    @Test public void valueOfAnotherTypeCountsAsAbsent() {
        FakePreferences preferences = new FakePreferences();
        preferences.values.put("k", true);
        SharedPreferencesStateStore store = new SharedPreferencesStateStore(preferences);

        assertNull(store.string("k"));
        assertTrue(store.strings("k").isEmpty());
        preferences.values.put("k", "text");
        assertFalse(store.flag("k"));
    }

    private static ILibraryRoot root() {
        return (ILibraryRoot) Proxy.newProxyInstance(ILibraryRoot.class.getClassLoader(),
                new Class<?>[] {ILibraryRoot.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("id")) return ROOT_ID;
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    /** In-memory SharedPreferences that, like Android, throws ClassCastException on a type mismatch and can simulate a failed disk write. */
    private static final class FakePreferences implements SharedPreferences {
        final Map<String, Object> values = new LinkedHashMap<>();
        boolean failNextCommit;

        @Override public Map<String, ?> getAll() { return new HashMap<>(values); }
        @Override public String getString(String key, String fallback) {
            return values.containsKey(key) ? (String) values.get(key) : fallback;
        }
        @SuppressWarnings("unchecked")
        @Override public Set<String> getStringSet(String key, Set<String> fallback) {
            return values.containsKey(key) ? (Set<String>) values.get(key) : fallback;
        }
        @Override public int getInt(String key, int fallback) { return fallback; }
        @Override public long getLong(String key, long fallback) { return fallback; }
        @Override public float getFloat(String key, float fallback) { return fallback; }
        @Override public boolean getBoolean(String key, boolean fallback) {
            return values.containsKey(key) ? (Boolean) values.get(key) : fallback;
        }
        @Override public boolean contains(String key) { return values.containsKey(key); }
        @Override public Editor edit() { return new FakeEditor(); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { }
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) { }

        private final class FakeEditor implements Editor {
            private final Map<String, Object> changes = new LinkedHashMap<>();
            private final Set<String> removals = new HashSet<>();

            @Override public Editor putString(String key, String value) { return put(key, value); }
            @Override public Editor putStringSet(String key, Set<String> value) { return put(key, value); }
            @Override public Editor putInt(String key, int value) { return put(key, value); }
            @Override public Editor putLong(String key, long value) { return put(key, value); }
            @Override public Editor putFloat(String key, float value) { return put(key, value); }
            @Override public Editor putBoolean(String key, boolean value) { return put(key, value); }
            @Override public Editor remove(String key) {
                changes.remove(key);
                removals.add(key);
                return this;
            }
            @Override public Editor clear() {
                values.clear();
                return this;
            }
            /** Like Android, memory is updated even when the simulated disk write fails. */
            @Override public boolean commit() {
                removals.forEach(values::remove);
                values.putAll(changes);
                boolean written = !failNextCommit;
                failNextCommit = false;
                return written;
            }
            @Override public void apply() { commit(); }

            private Editor put(String key, Object value) {
                removals.remove(key);
                changes.put(key, value);
                return this;
            }
        }
    }
}
