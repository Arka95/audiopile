package com.audiopile.app.audio.dsp;

/**
 * Stereo-linked brick-wall peak limiter with instant attack, a short hold and exponential release.
 * Guarantees no sample exceeds the ceiling, which prevents EQ boosts from clipping.
 * The hold spans a low bass cycle, so the gain stays steady instead of following the waveform.
 */
public final class PeakLimiter {
    public static final double DEFAULT_CEILING_DB = -0.3;
    private static final double HOLD_SECONDS = 0.03, RELEASE_SECONDS = 0.2;

    private final double ceiling;
    private double releaseCoefficient = 0;
    private double gain = 1;
    private int holdFrames, heldFrames;

    public PeakLimiter(double ceilingDb) {
        this.ceiling = Math.pow(10, ceilingDb / 20);
    }

    /** Set the sample rate used to derive the hold and release times. */
    public void configure(int sampleRate) {
        releaseCoefficient = Math.exp(-1.0 / (RELEASE_SECONDS * Math.max(1, sampleRate)));
        holdFrames = (int) (HOLD_SECONDS * sampleRate);
    }

    /**
     * Limit one interleaved frame in place. The frame peak sets the target gain;
     * gain drops immediately, holds, then recovers smoothly toward unity.
     */
    public void process(double[] frame, int channels) {
        double peak = 0;
        for (int i = 0; i < channels; i++) peak = Math.max(peak, Math.abs(frame[i]));
        double target = peak > ceiling ? ceiling / peak : 1;
        if (target < 1 && target <= gain) {
            gain = target;
            heldFrames = holdFrames;
        } else if (heldFrames > 0) {
            heldFrames--;
        } else {
            gain = Math.min(target, 1 + (gain - 1) * releaseCoefficient);
        }
        for (int i = 0; i < channels; i++) frame[i] *= gain;
    }

    public void reset() {
        gain = 1;
        heldFrames = 0;
    }
}
