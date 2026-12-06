package com.audiopile.app.audio.dsp;

/**
 * Designs biquad coefficients from musical parameters using the RBJ Audio EQ Cookbook.
 * Pure functions only; safe to call from UI and audio threads.
 */
public final class BiquadDesigner {
    private static final double MAX_NYQUIST_FRACTION = 0.49;

    private BiquadDesigner() {}

    /**
     * Build normalised coefficients for a filter shape at the given sample rate.
     * Frequencies at or above ~Nyquist collapse to a neutral or silent section to stay stable.
     */
    public static BiquadCoefficients design(FilterType type, double frequencyHz, double gainDb, double q,
                                            double sampleRate) {
        if (sampleRate <= 0 || frequencyHz <= 0 || q <= 0) return BiquadCoefficients.IDENTITY;
        if (frequencyHz >= sampleRate * MAX_NYQUIST_FRACTION) {
            return type == FilterType.HIGH_PASS || type == FilterType.BAND_PASS
                    ? new BiquadCoefficients(0, 0, 0, 0, 0) : BiquadCoefficients.IDENTITY;
        }
        double w0 = 2 * Math.PI * frequencyHz / sampleRate;
        double cos = Math.cos(w0), alpha = Math.sin(w0) / (2 * q);
        double a = Math.pow(10, gainDb / 40);
        return switch (type) {
            case PEAK -> normalise(1 + alpha * a, -2 * cos, 1 - alpha * a, 1 + alpha / a, -2 * cos, 1 - alpha / a);
            case LOW_SHELF -> lowShelf(a, cos, alpha);
            case HIGH_SHELF -> highShelf(a, cos, alpha);
            case LOW_PASS -> normalise((1 - cos) / 2, 1 - cos, (1 - cos) / 2, 1 + alpha, -2 * cos, 1 - alpha);
            case HIGH_PASS -> normalise((1 + cos) / 2, -(1 + cos), (1 + cos) / 2, 1 + alpha, -2 * cos, 1 - alpha);
            case NOTCH -> normalise(1, -2 * cos, 1, 1 + alpha, -2 * cos, 1 - alpha);
            case BAND_PASS -> normalise(alpha, 0, -alpha, 1 + alpha, -2 * cos, 1 - alpha);
        };
    }

    private static BiquadCoefficients lowShelf(double a, double cos, double alpha) {
        double root = 2 * Math.sqrt(a) * alpha;
        return normalise(a * ((a + 1) - (a - 1) * cos + root), 2 * a * ((a - 1) - (a + 1) * cos),
                a * ((a + 1) - (a - 1) * cos - root), (a + 1) + (a - 1) * cos + root,
                -2 * ((a - 1) + (a + 1) * cos), (a + 1) + (a - 1) * cos - root);
    }

    private static BiquadCoefficients highShelf(double a, double cos, double alpha) {
        double root = 2 * Math.sqrt(a) * alpha;
        return normalise(a * ((a + 1) + (a - 1) * cos + root), -2 * a * ((a - 1) + (a + 1) * cos),
                a * ((a + 1) + (a - 1) * cos - root), (a + 1) - (a - 1) * cos + root,
                2 * ((a - 1) - (a + 1) * cos), (a + 1) - (a - 1) * cos - root);
    }

    private static BiquadCoefficients normalise(double b0, double b1, double b2, double a0, double a1, double a2) {
        return new BiquadCoefficients(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0);
    }
}
