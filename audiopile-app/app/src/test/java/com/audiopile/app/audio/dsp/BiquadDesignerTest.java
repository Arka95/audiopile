package com.audiopile.app.audio.dsp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public class BiquadDesignerTest {
    private static final double FS = 48_000;

    @Test public void peakReachesItsGainAtTheCentreAndIsFlatFarAway() {
        BiquadCoefficients peak = BiquadDesigner.design(FilterType.PEAK, 1000, 6, 1.41, FS);
        assertEquals(6, peak.magnitudeDb(1000, FS), 0.01);
        assertEquals(0, peak.magnitudeDb(20, FS), 0.1);
    }

    @Test public void shelvesBoostOnlyTheirSide() {
        BiquadCoefficients low = BiquadDesigner.design(FilterType.LOW_SHELF, 105, 6, 0.707, FS);
        assertEquals(6, low.magnitudeDb(20, FS), 0.2);
        assertEquals(0, low.magnitudeDb(5000, FS), 0.1);
        BiquadCoefficients high = BiquadDesigner.design(FilterType.HIGH_SHELF, 10_000, -4, 0.707, FS);
        assertEquals(-4, high.magnitudeDb(20_000, FS), 0.5);
        assertEquals(0, high.magnitudeDb(200, FS), 0.1);
    }

    @Test public void passAndNotchFiltersAttenuateTheirStopBand() {
        assertTrue(BiquadDesigner.design(FilterType.HIGH_PASS, 100, 0, 0.707, FS).magnitudeDb(10, FS) < -35);
        assertTrue(BiquadDesigner.design(FilterType.LOW_PASS, 1000, 0, 0.707, FS).magnitudeDb(10_000, FS) < -35);
        assertTrue(BiquadDesigner.design(FilterType.NOTCH, 1000, 0, 5, FS).magnitudeDb(1000, FS) < -60);
    }

    @Test public void frequenciesAboveNyquistStayStable() {
        assertEquals(BiquadCoefficients.IDENTITY, BiquadDesigner.design(FilterType.PEAK, 30_000, 6, 1, 44_100));
        assertEquals(BiquadCoefficients.IDENTITY, BiquadDesigner.design(FilterType.LOW_PASS, 30_000, 0, 1, 44_100));
    }

    @Test public void cascadeRemainsStableForDeepLowFrequencyBoosts() {
        BiquadCascade cascade = new BiquadCascade(1);
        cascade.setSections(List.of(BiquadDesigner.design(FilterType.PEAK, 20, 12, 8, FS)));
        double max = 0;
        for (int i = 0; i < 480_000; i++) max = Math.max(max, Math.abs(cascade.process(0, Math.sin(i * 0.3))));
        assertTrue(Double.isFinite(max) && max < 10);
    }

    @Test public void limiterHoldsItsGainBetweenBassPeaksThenRecovers() {
        PeakLimiter limiter = new PeakLimiter(0);
        limiter.configure(48_000);
        limiter.process(new double[] {2}, 1);
        double[] frame = {0.1};
        for (int i = 0; i < 960; i++) {
            frame[0] = 0.1;
            limiter.process(frame, 1);
        }
        assertEquals(0.05, frame[0], 1e-9);
        for (int i = 0; i < 96_000; i++) {
            frame[0] = 0.1;
            limiter.process(frame, 1);
        }
        assertEquals(0.1, frame[0], 1e-4);
    }

    @Test public void limiterKeepsEveryFrameUnderTheCeiling() {
        PeakLimiter limiter = new PeakLimiter(PeakLimiter.DEFAULT_CEILING_DB);
        limiter.configure(48_000);
        double ceiling = Math.pow(10, PeakLimiter.DEFAULT_CEILING_DB / 20);
        for (int i = 0; i < 4800; i++) {
            double[] frame = {2 * Math.sin(i * 0.1), -3 * Math.sin(i * 0.1)};
            limiter.process(frame, 2);
            assertTrue(Math.abs(frame[0]) <= ceiling + 1e-12 && Math.abs(frame[1]) <= ceiling + 1e-12);
        }
    }
}
