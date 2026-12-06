package com.audiopile.app.audio.dsp;

import java.util.List;

/**
 * Runs a chain of biquad sections per channel in 64-bit transposed direct form II.
 * Keeps filter memory across coefficient updates so slider drags do not click.
 */
public final class BiquadCascade {
    private final int channels;
    private double[] coefficients = new double[0];
    private double[] state = new double[0];
    private int sections;

    public BiquadCascade(int channels) {
        this.channels = Math.max(1, channels);
    }

    /**
     * Replace the section coefficients. State is kept when the section count is unchanged,
     * otherwise it is cleared because old memory no longer matches the new chain.
     */
    public void setSections(List<BiquadCoefficients> list) {
        double[] next = new double[list.size() * 5];
        for (int i = 0; i < list.size(); i++) {
            BiquadCoefficients c = list.get(i);
            next[i * 5] = c.b0(); next[i * 5 + 1] = c.b1(); next[i * 5 + 2] = c.b2();
            next[i * 5 + 3] = c.a1(); next[i * 5 + 4] = c.a2();
        }
        if (list.size() != sections) {
            sections = list.size();
            state = new double[sections * channels * 2];
        }
        coefficients = next;
    }

    /** Process one sample for a channel through every section and return the output. */
    public double process(int channel, double sample) {
        double x = sample;
        int base = channel * sections * 2;
        for (int s = 0; s < sections; s++) {
            int c = s * 5, z = base + s * 2;
            double y = coefficients[c] * x + state[z];
            state[z] = coefficients[c + 1] * x - coefficients[c + 3] * y + state[z + 1];
            state[z + 1] = coefficients[c + 2] * x - coefficients[c + 4] * y;
            x = y;
        }
        return x;
    }

    /** Clear all filter memory, e.g. after a seek or format change. */
    public void reset() {
        java.util.Arrays.fill(state, 0);
    }
}
