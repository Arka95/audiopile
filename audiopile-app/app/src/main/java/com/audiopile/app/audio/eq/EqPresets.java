package com.audiopile.app.audio.eq;

import com.audiopile.app.audio.dsp.FilterType;

import java.util.ArrayList;
import java.util.List;

/**
 * Built-in presets: 10-band ISO graphic curves for genres/situations plus parametric fixes.
 * Graphic bands are octave-spaced peaking filters (Q ≈ 1.41) so neighbouring bands blend smoothly.
 */
public final class EqPresets {
    public static final double[] GRAPHIC_FREQUENCIES = {31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000};
    private static final double GRAPHIC_Q = 1.41;

    public static final EqPreset FLAT = graphic("Flat", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);

    private static final List<EqPreset> ALL = List.of(
            FLAT,
            graphic("Harman-style", 5, 5, 3, 0, 0, 0, 0, 1, 0, -1),
            graphic("Bass boost", 6, 5, 3, 0, 0, 0, 0, 0, 0, 0),
            graphic("Sub-bass rumble", 8, 5, 1, -1, 0, 0, 0, 0, 0, 0),
            graphic("Warm", 3, 3, 2, 1, 0, -1, -2, -2, -2, -3),
            graphic("Bright", 0, 0, 0, -1, 0, 1, 2, 3, 3, 2),
            graphic("V-shape", 5, 4, 2, 0, -2, -2, 0, 2, 4, 4),
            graphic("Vocal clarity", -2, -2, -1, 0, 2, 3, 3, 2, 0, -1),
            graphic("Acoustic", 2, 2, 1, 0, 0, 1, 2, 2, 1, 1),
            graphic("Rock", 4, 3, 1, -1, -1, 0, 2, 3, 3, 2),
            graphic("Classical", 2, 2, 1, 0, 0, 0, 0, 1, 2, 2),
            graphic("Jazz", 3, 2, 1, 1, -1, -1, 0, 1, 2, 2),
            graphic("Late night", 3, 2, 1, 0, 0, 0, 0, -1, -2, -3),
            graphic("Phone speaker", -12, -8, -2, 1, 2, 2, 1, 0, -1, -2),
            graphic("Car", 4, 3, 1, -1, -1, 0, 1, 2, 1, 0),
            graphic("De-harsh", 0, 0, 0, 0, 0, 0, -1, -3, -2, 0),
            parametric("Harman bass shelf", new EqBand(FilterType.LOW_SHELF, 105, 6, 0.7, true)),
            parametric("Rumble filter", new EqBand(FilterType.HIGH_PASS, 25, 0, 0.707, true),
                    new EqBand(FilterType.HIGH_PASS, 25, 0, 0.707, true)),
            parametric("Sibilance tamer", EqBand.peak(7000, -4, 3)),
            parametric("Air", new EqBand(FilterType.HIGH_SHELF, 12000, 3, 0.7, true)),
            parametric("Mud cut", EqBand.peak(300, -3, 1.2)));

    private EqPresets() {}

    public static List<EqPreset> builtIn() { return ALL; }

    /** Build a 10-band ISO graphic preset from gains in dB, lowest band first. */
    static EqPreset graphic(String name, double... gains) {
        List<EqBand> bands = new ArrayList<>(GRAPHIC_FREQUENCIES.length);
        for (int i = 0; i < GRAPHIC_FREQUENCIES.length; i++) {
            bands.add(EqBand.peak(GRAPHIC_FREQUENCIES[i], gains[i], GRAPHIC_Q));
        }
        return new EqPreset(name, bands, null, true);
    }

    private static EqPreset parametric(String name, EqBand... bands) {
        return new EqPreset(name, List.of(bands), null, true);
    }
}
