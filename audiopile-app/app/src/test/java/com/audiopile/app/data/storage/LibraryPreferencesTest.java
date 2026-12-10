package com.audiopile.app.data.storage;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import com.audiopile.app.recommendations.RecommendationSettings;
import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

/** Automatic defaults accept only the granted internal Audiopile root, regardless of casing. */
public class LibraryPreferencesTest {
    @Test public void defaultRootAcceptsCaseVariantsButNotOtherFoldersOrVolumes() {
        String provider = "com.android.externalstorage.documents";
        assertTrue(LibraryPreferences.isDefaultDocument(provider, "primary:Audiopile"));
        assertTrue(LibraryPreferences.isDefaultDocument(provider, "primary:audiopile"));
        assertTrue(LibraryPreferences.isDefaultDocument(provider, "PRIMARY:AUDIOPILE"));
        assertFalse(LibraryPreferences.isDefaultDocument(provider, "primary:Audiopile/Music"));
        assertFalse(LibraryPreferences.isDefaultDocument(provider, "primary:Other"));
        assertFalse(LibraryPreferences.isDefaultDocument(provider, "1234-5678:Audiopile"));
        assertFalse(LibraryPreferences.isDefaultDocument("other.provider", "primary:Audiopile"));
    }

    @Test public void recommendationDefaultsAndValidatedChoicesSurviveNewPreferenceReaders() {
        var storage = new PreferenceFile();
        var preferences = new LibraryPreferences(storage);
        assertEquals(new RecommendationSettings(true, 5), preferences.getRecommendationSettings());
        preferences.setRecommendationSettings(new RecommendationSettings(false, 3));
        assertEquals(new RecommendationSettings(false, 3),
                new LibraryPreferences(storage).getRecommendationSettings());
        preferences.setRecommendationSettings(new RecommendationSettings(true, 8));
        assertEquals(new RecommendationSettings(true, 8),
                new LibraryPreferences(storage).getRecommendationSettings());
        assertThrows(IllegalArgumentException.class, () -> new RecommendationSettings(true, 2));
        assertThrows(IllegalArgumentException.class, () -> new RecommendationSettings(false, 9));
    }

    @Test public void malformedCountsAndTypesRecoverAtThePreferenceBoundaryWithoutChangingEnableChoice() {
        var storage = new PreferenceFile();
        storage.values.put("recommendations_enabled", false);
        var preferences = new LibraryPreferences(storage);
        for (Object invalid : new Object[] {2, 9, "8"}) {
            storage.values.put("recommendation_count", invalid);
            assertEquals(new RecommendationSettings(false, 5), preferences.getRecommendationSettings());
        }
        storage.values.put("recommendations_enabled", "false");
        assertEquals(new RecommendationSettings(true, 5), preferences.getRecommendationSettings());
    }

    @Test public void livePreferenceObservationDeliversNewSettingsAndDetachesWithoutAffectingStorage() {
        var storage = new PreferenceFile();
        var preferences = new LibraryPreferences(storage);
        var observed = new ArrayList<RecommendationSettings>();
        Runnable detach = preferences.observeRecommendationSettings(observed::add);
        var updated = new RecommendationSettings(false, 3);
        preferences.setRecommendationSettings(updated);
        assertEquals(updated, observed.get(observed.size() - 1));
        int delivered = observed.size();
        detach.run();
        preferences.setRecommendationSettings(new RecommendationSettings(true, 8));
        assertEquals(delivered, observed.size());
        assertEquals(new RecommendationSettings(true, 8), preferences.getRecommendationSettings());
    }

    /** Emulate one atomic preference file, including real type failures and observer notifications. */
    private static final class PreferenceFile extends ContextWrapper {
        final Map<String, Object> values = new HashMap<>();
        final Set<SharedPreferences.OnSharedPreferenceChangeListener> listeners = new HashSet<>();
        final SharedPreferences store = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(), new Class<?>[] {SharedPreferences.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getBoolean", "getInt" -> values.getOrDefault((String) args[0], args[1]);
                    case "edit" -> editor();
                    case "registerOnSharedPreferenceChangeListener" -> {
                        listeners.add((SharedPreferences.OnSharedPreferenceChangeListener) args[0]);
                        yield null;
                    }
                    case "unregisterOnSharedPreferenceChangeListener" -> {
                        listeners.remove(args[0]);
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        PreferenceFile() { super(null); }
        @Override public Context getApplicationContext() { return this; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) { return store; }

        private SharedPreferences.Editor editor() {
            Map<String, Object> pending = new HashMap<>();
            return (SharedPreferences.Editor) Proxy.newProxyInstance(
                    SharedPreferences.Editor.class.getClassLoader(), new Class<?>[] {SharedPreferences.Editor.class},
                    (proxy, method, args) -> {
                        if (method.getName().startsWith("put")) {
                            pending.put((String) args[0], args[1]);
                            return proxy;
                        }
                        if (method.getName().equals("apply") || method.getName().equals("commit")) {
                            values.putAll(pending);
                            for (String key : pending.keySet()) {
                                for (var listener : Set.copyOf(listeners)) {
                                    listener.onSharedPreferenceChanged(store, key);
                                }
                            }
                            return method.getName().equals("commit") ? true : null;
                        }
                        throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
