package com.audiopile.app.audio.eq;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.C;
import androidx.media3.common.audio.AudioProcessor;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

public class EqualizerAudioProcessorTest {
    private static final int RATE = 48_000;
    private static final double TONE_HZ = 1000;

    @Test public void disabledEqualizerPassesAudioThroughUnchanged() throws Exception {
        ByteBuffer input = sine(0.25);
        short[] out = run(EqSettings.defaults(), input.duplicate().order(ByteOrder.nativeOrder()));
        input.rewind();
        for (short sample : out) assertEquals(input.getShort(), sample);
    }

    @Test public void peakBandBoostsItsFrequency() throws Exception {
        EqSettings settings = EqSettings.defaults().withBands(List.of(EqBand.peak(TONE_HZ, 6, 1.41)))
                .withPreamp(false, 0).withLimiter(false).withEnabled(true);
        short[] out = run(settings, sine(0.1));
        assertEquals(0.1 * Math.pow(10, 6 / 20.0), steadyPeak(out), 0.01);
    }

    @Test public void limiterPreventsClippingFromLargeBoosts() throws Exception {
        EqSettings settings = EqSettings.defaults().withBands(List.of(EqBand.peak(TONE_HZ, 12, 1)))
                .withPreamp(false, 0).withEnabled(true);
        short[] out = run(settings, sine(0.9));
        assertTrue(steadyPeak(out) <= Math.pow(10, -0.3 / 20) + 0.001);
    }

    @Test public void automaticVolumeLimitsPeaksEvenWithTheLimiterSwitchOff() throws Exception {
        EqSettings settings = EqSettings.defaults().withBands(List.of(EqBand.peak(TONE_HZ, 12, 4)))
                .withLimiter(false).withEnabled(true);
        assertTrue(steadyPeak(run(settings, sine(0.9))) <= Math.pow(10, -0.3 / 20) + 0.001);
    }

    private static short[] run(EqSettings settings, ByteBuffer input) throws Exception {
        EqualizerAudioProcessor processor = new EqualizerAudioProcessor(() -> settings);
        processor.configure(new AudioProcessor.AudioFormat(RATE, 2, C.ENCODING_PCM_16BIT));
        processor.flush();
        processor.queueInput(input);
        ByteBuffer output = processor.getOutput();
        short[] samples = new short[output.remaining() / 2];
        output.asShortBuffer().get(samples);
        return samples;
    }

    /** Stereo 16-bit sine of {@link #TONE_HZ} lasting half a second. */
    private static ByteBuffer sine(double amplitude) {
        int frames = RATE / 2;
        ByteBuffer buffer = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder());
        for (int i = 0; i < frames; i++) {
            short value = (short) Math.round(amplitude * 32767 * Math.sin(2 * Math.PI * TONE_HZ * i / RATE));
            buffer.putShort(value).putShort(value);
        }
        buffer.flip();
        return buffer;
    }

    /** Peak level of the second half, after filters and limiter have settled. */
    private static double steadyPeak(short[] samples) {
        double peak = 0;
        for (int i = samples.length / 2; i < samples.length; i++) peak = Math.max(peak, Math.abs(samples[i]) / 32767.0);
        return peak;
    }
}
