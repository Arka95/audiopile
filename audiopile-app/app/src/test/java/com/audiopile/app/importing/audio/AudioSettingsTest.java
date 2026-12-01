package com.audiopile.app.importing.audio;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

/** Source selection preferences are independent of extraction and never invent a source bitrate. */
public class AudioSettingsTest {
    @Test public void defaultsRecoverFromMissingAndInvalidStoredPreferences() {
        assertEquals(new AudioSettings(AudioFormat.M4A, 192), AudioSettings.restore(null, -1));
        assertEquals(new AudioSettings(AudioFormat.M4A, 192), AudioSettings.restore("mp3", 42));
        assertEquals(new AudioSettings(AudioFormat.WEBM, 256), AudioSettings.restore("webm", 256));
    }

    @Test public void choosesHighestOfferedBitrateAtOrBelowPreferenceWithinContainer() {
        var low = new AudioFormat.Stream("https://example.test/low", AudioFormat.M4A, 128);
        var high = new AudioFormat.Stream("https://example.test/high", AudioFormat.M4A, 256);
        var opus = new AudioFormat.Stream("https://example.test/opus", AudioFormat.WEBM, 160);
        assertEquals(low, AudioFormat.M4A.select(List.of(low, high, opus), 192));
        assertEquals(high, AudioFormat.M4A.select(List.of(low, high, opus), 320));
        assertEquals(opus, AudioFormat.WEBM.select(List.of(low, high, opus), 192));
    }

    @Test public void usesLowestAbovePreferenceThenUnknownAndRejectsAbsentContainer() {
        var above = new AudioFormat.Stream("https://example.test/256", AudioFormat.M4A, 256);
        var higher = new AudioFormat.Stream("https://example.test/320", AudioFormat.M4A, 320);
        var unknown = new AudioFormat.Stream("https://example.test/unknown", AudioFormat.M4A, -1);
        assertEquals(above, AudioFormat.M4A.select(List.of(higher, unknown, above), 192));
        assertEquals(unknown, AudioFormat.M4A.select(List.of(unknown), 192));
        assertThrows(IllegalArgumentException.class, () -> AudioFormat.WEBM.select(List.of(above), 192));
    }
}
