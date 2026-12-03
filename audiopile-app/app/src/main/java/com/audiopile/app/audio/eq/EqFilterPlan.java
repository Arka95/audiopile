package com.audiopile.app.audio.eq;

import com.audiopile.app.audio.dsp.BiquadCoefficients;
import com.audiopile.app.audio.dsp.BiquadDesigner;
import com.audiopile.app.audio.dsp.FilterType;

import java.util.ArrayList;
import java.util.List;

/**
 * Turns {@link EqSettings} into concrete biquad sections and a preamp gain for one sample rate.
 * Shared by the audio processor and the response-curve view so both always agree.
 */
public record EqFilterPlan(List<BiquadCoefficients> sections, double preampDb) {
    static final double TONE_BASS_HZ = 105, TONE_TREBLE_HZ = 10_000;
    static final double LOUDNESS_BASS_HZ = 80, LOUDNESS_TREBLE_HZ = 9_000, LOUDNESS_TREBLE_SHARE = 0.4;
    private static final double SHELF_Q = 0.707;
    private static final int HEADROOM_POINTS = 160;

    /**
     * Build sections from enabled bands, tone shelves and loudness shelves.
     * Auto preamp subtracts the largest boost of the combined curve so peaks stay below 0 dBFS.
     */
    public static EqFilterPlan build(EqSettings settings, double sampleRate) {
        List<BiquadCoefficients> sections = new ArrayList<>();
        for (EqBand band : settings.bands()) {
            if (band.enabled()) sections.add(BiquadDesigner.design(band.type(), band.frequencyHz(), band.gainDb(),
                    band.q(), sampleRate));
        }
        addShelf(sections, FilterType.LOW_SHELF, TONE_BASS_HZ, settings.bassDb(), sampleRate);
        addShelf(sections, FilterType.HIGH_SHELF, TONE_TREBLE_HZ, settings.trebleDb(), sampleRate);
        addShelf(sections, FilterType.LOW_SHELF, LOUDNESS_BASS_HZ, settings.loudnessDb(), sampleRate);
        addShelf(sections, FilterType.HIGH_SHELF, LOUDNESS_TREBLE_HZ,
                settings.loudnessDb() * LOUDNESS_TREBLE_SHARE, sampleRate);
        double preamp = settings.autoPreamp() ? -Math.max(0, peakDb(sections, sampleRate)) : settings.preampDb();
        return new EqFilterPlan(List.copyOf(sections), preamp);
    }

    /** Linear gain for the preamp stage. */
    public double preampGain() {
        return Math.pow(10, preampDb / 20);
    }

    /** Combined response of all sections in dB at one frequency (preamp excluded). */
    public double responseDb(double frequencyHz, double sampleRate) {
        double total = 0;
        for (BiquadCoefficients section : sections) total += section.magnitudeDb(frequencyHz, sampleRate);
        return total;
    }

    private static double peakDb(List<BiquadCoefficients> sections, double sampleRate) {
        double max = Double.NEGATIVE_INFINITY;
        double top = Math.min(20_000, sampleRate * 0.45);
        EqFilterPlan probe = new EqFilterPlan(sections, 0);
        for (int i = 0; i < HEADROOM_POINTS; i++) {
            double frequency = 20 * Math.pow(top / 20, i / (double) (HEADROOM_POINTS - 1));
            max = Math.max(max, probe.responseDb(frequency, sampleRate));
        }
        return max;
    }

    private static void addShelf(List<BiquadCoefficients> sections, FilterType type, double frequency,
                                 double gainDb, double sampleRate) {
        if (gainDb != 0) sections.add(BiquadDesigner.design(type, frequency, gainDb, SHELF_Q, sampleRate));
    }
}
