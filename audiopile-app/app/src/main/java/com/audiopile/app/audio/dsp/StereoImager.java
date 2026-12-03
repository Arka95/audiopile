package com.audiopile.app.audio.dsp;

/**
 * Stereo stage: balance, mid/side width and headphone crossfeed for two-channel frames.
 * Crossfeed mixes a low-passed copy of the opposite channel, as in Bauer/bs2b designs.
 */
public final class StereoImager {
    private static final double CROSSFEED_CUTOFF_HZ = 700;

    private double leftGain = 1, rightGain = 1, width = 1, crossfeed = 0;
    private double lowpassCoefficient;
    private double leftLow, rightLow;

    /**
     * Configure stage parameters.
     * balance -1..1 (left..right), width 0..2 (mono..wide), crossfeed 0..1.
     */
    public void configure(int sampleRate, double balance, double width, double crossfeed) {
        this.leftGain = Math.min(1, 1 - balance);
        this.rightGain = Math.min(1, 1 + balance);
        this.width = width;
        this.crossfeed = crossfeed;
        lowpassCoefficient = Math.exp(-2 * Math.PI * CROSSFEED_CUTOFF_HZ / Math.max(1, sampleRate));
    }

    /** Whether the stage leaves audio untouched, so the processor can skip it. */
    public boolean isNeutral() {
        return leftGain == 1 && rightGain == 1 && width == 1 && crossfeed == 0;
    }

    /** Process one interleaved stereo frame in place. */
    public void process(double[] frame) {
        double left = frame[0], right = frame[1];
        if (width != 1) {
            double mid = (left + right) / 2, side = (left - right) / 2 * width;
            left = mid + side;
            right = mid - side;
        }
        if (crossfeed > 0) {
            leftLow = left + (leftLow - left) * lowpassCoefficient;
            rightLow = right + (rightLow - right) * lowpassCoefficient;
            double norm = 1 / (1 + crossfeed);
            double mixedLeft = (left + crossfeed * rightLow) * norm;
            right = (right + crossfeed * leftLow) * norm;
            left = mixedLeft;
        }
        frame[0] = left * leftGain;
        frame[1] = right * rightGain;
    }

    public void reset() {
        leftLow = 0;
        rightLow = 0;
    }
}
