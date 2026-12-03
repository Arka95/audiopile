package com.audiopile.app.audio.eq;

import com.audiopile.app.audio.dsp.FilterType;

/**
 * One equalizer band: filter shape, centre/corner frequency, gain, Q and on/off state.
 * Values are clamped to safe audible ranges on construction.
 */
public record EqBand(FilterType type, double frequencyHz, double gainDb, double q, boolean enabled) {
    public static final double MIN_FREQUENCY_HZ = 10;
    public static final double MAX_FREQUENCY_HZ = 22_000;
    public static final double MAX_GAIN_DB = 24;
    public static final double MIN_Q = 0.1;
    public static final double MAX_Q = 12;

    public EqBand {
        if (type == null) type = FilterType.PEAK;
        frequencyHz = clamp(frequencyHz, MIN_FREQUENCY_HZ, MAX_FREQUENCY_HZ);
        gainDb = clamp(gainDb, -MAX_GAIN_DB, MAX_GAIN_DB);
        q = clamp(q, MIN_Q, MAX_Q);
    }

    /** Peaking band that is enabled, the most common graphic/parametric band. */
    public static EqBand peak(double frequencyHz, double gainDb, double q) {
        return new EqBand(FilterType.PEAK, frequencyHz, gainDb, q, true);
    }

    public EqBand withType(FilterType value) { return new EqBand(value, frequencyHz, gainDb, q, enabled); }
    public EqBand withFrequency(double value) { return new EqBand(type, value, gainDb, q, enabled); }
    public EqBand withGain(double value) { return new EqBand(type, frequencyHz, value, q, enabled); }
    public EqBand withQ(double value) { return new EqBand(type, frequencyHz, gainDb, value, enabled); }
    public EqBand withEnabled(boolean value) { return new EqBand(type, frequencyHz, gainDb, q, value); }

    static double clamp(double value, double min, double max) {
        return Double.isNaN(value) ? min : Math.max(min, Math.min(max, value));
    }
}
