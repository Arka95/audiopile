package com.audiopile.app.audio.eq;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;

import com.audiopile.app.audio.dsp.BiquadCascade;
import com.audiopile.app.audio.dsp.PeakLimiter;
import com.audiopile.app.audio.dsp.StereoImager;

import java.nio.ByteBuffer;
import java.util.function.Supplier;

/**
 * Media3 audio processor running the Audiopile DSP chain on decoded PCM:
 * preamp → parametric bands, tone and loudness shelves → stereo stage → peak limiter.
 * Settings are read lock-free from a supplier and re-planned only when the snapshot changes.
 */
@OptIn(markerClass = UnstableApi.class)
public final class EqualizerAudioProcessor extends BaseAudioProcessor {
    private static final double PCM16_SCALE = 32768.0;

    private final Supplier<EqSettings> settings;
    private final PeakLimiter limiter = new PeakLimiter(PeakLimiter.DEFAULT_CEILING_DB);
    private final StereoImager stereo = new StereoImager();
    private BiquadCascade cascade;
    private double[] frame;
    private EqSettings applied;
    private boolean limiterOn;
    private double preamp = 1, previousPreamp = 1;

    public EqualizerAudioProcessor(Supplier<EqSettings> settings) {
        this.settings = settings;
    }

    /** Accept 16-bit or float PCM and output the same format; anything else bypasses the chain. */
    @Override protected AudioFormat onConfigure(AudioFormat input) throws UnhandledAudioFormatException {
        if (input.encoding != C.ENCODING_PCM_16BIT && input.encoding != C.ENCODING_PCM_FLOAT) {
            throw new UnhandledAudioFormatException(input);
        }
        return input;
    }

    /**
     * Copy input to output untouched when disabled; otherwise process every frame.
     * Coefficients are rebuilt only when a new settings snapshot is observed.
     */
    @Override public void queueInput(ByteBuffer input) {
        int size = input.remaining();
        if (size == 0) return;
        ByteBuffer output = replaceOutputBuffer(size);
        EqSettings current = settings.get();
        if (current == null || !current.enabled()) {
            output.put(input);
            applied = null;
        } else {
            if (cascade == null) prepare();
            if (current != applied) apply(current);
            if (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT) processFloat(input, output);
            else processPcm16(input, output);
        }
        output.flip();
    }

    @Override protected void onFlush() {
        prepare();
    }

    @Override protected void onReset() {
        cascade = null;
        applied = null;
    }

    private void prepare() {
        cascade = new BiquadCascade(inputAudioFormat.channelCount);
        frame = new double[Math.max(1, inputAudioFormat.channelCount)];
        limiter.reset();
        stereo.reset();
        applied = null;
    }

    private void apply(EqSettings next) {
        int sampleRate = inputAudioFormat.sampleRate;
        EqFilterPlan plan = EqFilterPlan.build(next, sampleRate);
        cascade.setSections(plan.sections());
        preamp = plan.preampGain();
        if (applied == null) previousPreamp = preamp;
        stereo.configure(sampleRate, next.balance(), next.width(), next.crossfeed());
        limiter.configure(sampleRate);
        limiterOn = next.limiterActive();
        applied = next;
    }

    private void processPcm16(ByteBuffer input, ByteBuffer output) {
        int channels = frame.length;
        int frames = input.remaining() / (2 * channels);
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < channels; c++) frame[c] = input.getShort() / PCM16_SCALE;
            processFrame(f, frames);
            for (int c = 0; c < channels; c++) {
                double value = Math.max(-1, Math.min(1, frame[c])) * (PCM16_SCALE - 1);
                output.putShort((short) Math.round(value));
            }
        }
        output.put(input);
        previousPreamp = preamp;
    }

    private void processFloat(ByteBuffer input, ByteBuffer output) {
        int channels = frame.length;
        int frames = input.remaining() / (4 * channels);
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < channels; c++) frame[c] = input.getFloat();
            processFrame(f, frames);
            for (int c = 0; c < channels; c++) output.putFloat((float) frame[c]);
        }
        output.put(input);
        previousPreamp = preamp;
    }

    /** Apply the full chain to the shared frame; preamp ramps across the buffer to avoid zipper noise. */
    private void processFrame(int index, int frames) {
        double gain = previousPreamp + (preamp - previousPreamp) * (index + 1) / frames;
        for (int c = 0; c < frame.length; c++) frame[c] = cascade.process(c, frame[c] * gain);
        if (frame.length == 2 && !stereo.isNeutral()) stereo.process(frame);
        if (limiterOn) limiter.process(frame, frame.length);
    }
}
