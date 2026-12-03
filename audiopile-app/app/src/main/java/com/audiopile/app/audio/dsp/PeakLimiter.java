package com.audiopile.app.audio.dsp;

/**
 * Stereo-linked brick-wall peak limiter with instant attack and exponential release.
 * Guarantees no sample exceeds the ceiling, which prevents EQ boosts from clipping.
 */
public final class PeakLimiter {
    public static final double DEFAULT_CEILING_DB = -0.3;
    private static final double RELEASE_SECONDS = 0.05;

    private final double ceiling;
    private double releaseCoefficient = 0;
    private double gain = 1;

    public PeakLimiter(double ceilingDb) {
        this.ceiling = Math.pow(10, ceilingDb / 20);
    }

    /** Set the sample rate used to derive the release time constant. */
    public void configure(int sampleRate) {
        releaseCoefficient = Math.exp(-1.0 / (RELEASE_SECONDS * Math.max(1, sampleRate)));
    }

    /**
     * Limit one interleaved frame in place. The frame peak sets the target gain;
     * gain drops immediately and recovers smoothly toward unity.
     */
    public void process(double[] frame, int channels) {
        double peak = 0;
        for (int i = 0; i < channels; i++) peak = Math.max(peak, Math.abs(frame[i]));
        double target = peak > ceiling ? ceiling / peak : 1;
        gain = target < gain ? target : target + (gain - target) * releaseCoefficient;
        for (int i = 0; i < channels; i++) frame[i] *= gain;
    }

    public void reset() {
        gain = 1;
    }
}
