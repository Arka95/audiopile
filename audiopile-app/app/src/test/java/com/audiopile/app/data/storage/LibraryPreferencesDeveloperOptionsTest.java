package com.audiopile.app.data.storage;

import android.content.SharedPreferences;

import com.audiopile.core.DeveloperOptions;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/** The Developer options default to off and survive a corrupt stored value. */
public class LibraryPreferencesDeveloperOptionsTest {
    @Test public void missingValuesMeanBothOptionsAreOff() {
        assertEquals(DeveloperOptions.OFF, LibraryPreferences.developerOptions(preferences(Map.of())));
    }

    @Test public void storedSwitchesAreReadIndependently() {
        assertEquals(new DeveloperOptions(true, false), LibraryPreferences.developerOptions(
                preferences(Map.of("developer_database_staging", true))));
        assertEquals(new DeveloperOptions(false, true), LibraryPreferences.developerOptions(
                preferences(Map.of("developer_record_performance", true))));
    }

    @Test public void aValueOfTheWrongTypeReadsAsOff() {
        assertEquals(DeveloperOptions.OFF, LibraryPreferences.developerOptions(
                preferences(Map.of("developer_database_staging", "yes", "developer_record_performance", 1))));
    }

    /** A read-only SharedPreferences over {@code values} that throws ClassCastException like the real one. */
    private static SharedPreferences preferences(Map<String, Object> values) {
        return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[] {SharedPreferences.class}, (proxy, method, arguments) -> {
                    if (!method.getName().equals("getBoolean")) throw new UnsupportedOperationException();
                    Object value = values.get((String) arguments[0]);
                    return value == null ? arguments[1] : (Boolean) value;
                });
    }
}
