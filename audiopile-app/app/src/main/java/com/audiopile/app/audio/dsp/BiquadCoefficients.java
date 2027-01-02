package com.audiopile.app.audio.dsp;

/**
 * Normalised second-order IIR coefficients (a0 = 1) for one biquad section.
 * Also evaluates the section's magnitude response for curve drawing and automatic volume.
 */
public record BiquadCoefficients(double b0, double b1, double b2, double a1, double a2) {
    public static final BiquadCoefficients IDENTITY = new BiquadCoefficients(1, 0, 0, 0, 0);

    /**
     * Return the gain in dB at a frequency by evaluating H(e^jw) directly.
     * Uses explicit real/imaginary sums to avoid allocating complex objects.
     */
    public double magnitudeDb(double frequencyHz, double sampleRate) {
        double w = 2 * Math.PI * frequencyHz / sampleRate;
        double cos1 = Math.cos(w), sin1 = Math.sin(w), cos2 = Math.cos(2 * w), sin2 = Math.sin(2 * w);
        double numRe = b0 + b1 * cos1 + b2 * cos2, numIm = -(b1 * sin1 + b2 * sin2);
        double denRe = 1 + a1 * cos1 + a2 * cos2, denIm = -(a1 * sin1 + a2 * sin2);
        double power = (numRe * numRe + numIm * numIm) / Math.max(1e-30, denRe * denRe + denIm * denIm);
        return 10 * Math.log10(Math.max(1e-30, power));
    }
}
