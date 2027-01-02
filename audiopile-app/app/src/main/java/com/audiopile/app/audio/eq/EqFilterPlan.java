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
    private static final int CURVE_POINTS = 160;
    /** Highest level above full scale that automatic volume leaves for the peak limiter to handle. */
    private static final double MAX_OVERSHOOT_DB = 6;
    private static final double LOUDNESS_MIN_HZ = 30, LOUDNESS_MAX_HZ = 16_000;

    /**
     * Build sections from enabled bands, tone shelves and loudness shelves.
     * Automatic volume replaces the manual preamp when it is on.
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
        double preamp = settings.autoPreamp() ? automaticPreampDb(sections, sampleRate) : settings.preampDb();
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

    /**
     * Lower the level by the loudness the curve adds to typical music, so turning the equalizer on
     * keeps about the same volume. Never amplifies; very large boosts are lowered further.
     */
    private static double automaticPreampDb(List<BiquadCoefficients> sections, double sampleRate) {
        EqFilterPlan curve = new EqFilterPlan(sections, 0);
        EqFilterPlan hearing = new EqFilterPlan(List.of(
                BiquadDesigner.design(FilterType.HIGH_SHELF, 1500, 4, SHELF_Q, sampleRate),
                BiquadDesigner.design(FilterType.HIGH_PASS, 38, 0, 0.5, sampleRate)), 0);
        double top = Math.min(20_000, sampleRate * 0.45);
        double peak = Double.NEGATIVE_INFINITY, before = 0, after = 0;
        for (int i = 0; i < CURVE_POINTS; i++) {
            double frequency = 20 * Math.pow(top / 20, i / (double) (CURVE_POINTS - 1));
            double gain = curve.responseDb(frequency, sampleRate);
            peak = Math.max(peak, gain);
            if (frequency < LOUDNESS_MIN_HZ || frequency > LOUDNESS_MAX_HZ) continue;
            double audible = hearing.responseDb(frequency, sampleRate);
            before += Math.pow(10, audible / 10);
            after += Math.pow(10, (audible + gain) / 10);
        }
        double addedLoudness = 10 * Math.log10(after / before);
        return Math.min(0, Math.min(-addedLoudness, MAX_OVERSHOOT_DB - peak));
    }

    private static void addShelf(List<BiquadCoefficients> sections, FilterType type, double frequency,
                                 double gainDb, double sampleRate) {
        if (gainDb != 0) sections.add(BiquadDesigner.design(type, frequency, gainDb, SHELF_Q, sampleRate));
    }
}
