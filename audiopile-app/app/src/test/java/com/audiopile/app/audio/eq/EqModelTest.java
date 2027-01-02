package com.audiopile.app.audio.eq;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.app.audio.dsp.FilterType;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public class EqModelTest {
    @Test public void automaticVolumeOffsetsAddedLoudnessInsteadOfTheWholeBoost() {
        EqSettings everything = EqSettings.defaults().withBands(List.of(
                new EqBand(FilterType.LOW_SHELF, 1000, 5, 0.707, true),
                new EqBand(FilterType.HIGH_SHELF, 1000, 5, 0.707, true)));
        assertEquals(-5, preamp(everything), 0.1);
        double bass = preamp(EqSettings.defaults().withTone(6, 0, 0));
        assertTrue("bass " + bass, bass < 0 && bass > -2);
        assertEquals(-2.5, preamp(everything.withPreamp(false, -2.5)), 0);
    }

    @Test public void automaticVolumeNeverAmplifiesAndLimitsVeryLargeBoosts() {
        assertEquals(0, preamp(EqSettings.defaults()), 1e-9);
        assertEquals(0, preamp(EqSettings.defaults().withTone(-12, -12, 0)), 0);
        EqSettings narrow = EqSettings.defaults().withBands(List.of(EqBand.peak(50, 20, 4)));
        EqFilterPlan plan = EqFilterPlan.build(narrow, 48_000);
        assertEquals(6, plan.responseDb(50, 48_000) + plan.preampDb(), 0.2);
    }

    @Test public void musicalPresetsSoundClearlyDifferent() {
        List<EqPreset> musical = EqPresets.builtIn().stream()
                .filter(p -> p.bands().size() == EqPresets.GRAPHIC_FREQUENCIES.length
                        && !p.name().equals("De-harsh")).toList();
        for (int a = 0; a < musical.size(); a++) {
            for (int b = a + 1; b < musical.size(); b++) {
                double difference = averageDifferenceDb(musical.get(a), musical.get(b));
                assertTrue(musical.get(a).name() + " / " + musical.get(b).name() + " " + difference, difference >= 1);
            }
        }
    }

    private static double preamp(EqSettings settings) {
        return EqFilterPlan.build(settings, 48_000).preampDb();
    }

    /** Average gap between two curves from 30 Hz to 16 kHz after matching their overall level. */
    private static double averageDifferenceDb(EqPreset a, EqPreset b) {
        EqFilterPlan first = EqFilterPlan.build(EqSettings.defaults().withPreset(a), 48_000);
        EqFilterPlan second = EqFilterPlan.build(EqSettings.defaults().withPreset(b), 48_000);
        double[] gaps = java.util.stream.IntStream.range(0, 100).mapToDouble(i -> {
            double frequency = 30 * Math.pow(16_000 / 30.0, i / 99.0);
            return first.responseDb(frequency, 48_000) - second.responseDb(frequency, 48_000);
        }).toArray();
        double level = java.util.Arrays.stream(gaps).average().orElse(0);
        return java.util.Arrays.stream(gaps).map(gap -> Math.abs(gap - level)).average().orElse(0);
    }

    @Test public void disabledBandsAndNeutralToneAddNoSections() {
        EqSettings settings = EqSettings.defaults()
                .withBands(List.of(EqBand.peak(1000, 6, 1).withEnabled(false)));
        assertTrue(EqFilterPlan.build(settings, 48_000).sections().isEmpty());
        assertEquals(2, EqFilterPlan.build(settings.withTone(3, -3, 0), 48_000).sections().size());
    }

    @Test public void parsesAutoEqParametricFiles() {
        EqPreset preset = AutoEqImporter.parse("HD 600", String.join("\n",
                "Preamp: -6.4 dB",
                "Filter 1: ON LSC Fc 105 Hz Gain 6.2 dB Q 0.70",
                "Filter 2: ON PK Fc 2890 Hz Gain -3,1 dB Q 2.04",
                "Filter 3: OFF HSC Fc 10000 Hz Gain -1.5 dB",
                "Filter 4: ON XX Fc 100 Hz Gain 1 dB Q 1"));
        assertEquals(-6.4, preset.preampDb(), 0);
        assertEquals(3, preset.bands().size());
        assertEquals(FilterType.LOW_SHELF, preset.bands().get(0).type());
        assertEquals(2890, preset.bands().get(1).frequencyHz(), 1e-9);
        assertEquals(-3.1, preset.bands().get(1).gainDb(), 1e-9);
        assertFalse(preset.bands().get(2).enabled());
        assertEquals(0.707, preset.bands().get(2).q(), 0);
    }

    @Test public void rejectsTextWithoutFilters() {
        assertThrows(IllegalArgumentException.class, () -> AutoEqImporter.parse("x", "Preamp: -3 dB"));
    }

    @Test public void snapshotRoundTripsThroughJson() {
        EqSettings settings = EqSettings.defaults().withPreset(EqPresets.builtIn().get(1)).withTone(2, -1, 4)
                .withStereo(-0.2, 1.3, 0.4).withLimiter(false).withPreamp(false, -3);
        EqPreset custom = new EqPreset("Mine", List.of(new EqBand(FilterType.NOTCH, 60, 0, 8, true)), null, false);
        EqJson.Snapshot decoded = EqJson.decode(EqJson.encode(
                new EqJson.Snapshot(false, Map.of(OutputRoute.BLUETOOTH, settings), List.of(custom))));
        assertFalse(decoded.perOutput());
        assertEquals(settings, decoded.profiles().get(OutputRoute.BLUETOOTH));
        assertEquals(custom, decoded.presets().get(0));
        assertNull(decoded.presets().get(0).preampDb());
    }

    @Test public void corruptSnapshotFallsBackToEmpty() {
        assertTrue(EqJson.decode("{not json").profiles().isEmpty());
    }

    @Test public void bandValuesAreClampedToSafeRanges() {
        EqBand band = new EqBand(null, 1, 99, 0, true);
        assertEquals(FilterType.PEAK, band.type());
        assertEquals(EqBand.MIN_FREQUENCY_HZ, band.frequencyHz(), 0);
        assertEquals(EqBand.MAX_GAIN_DB, band.gainDb(), 0);
        assertEquals(EqBand.MIN_Q, band.q(), 0);
    }
}
