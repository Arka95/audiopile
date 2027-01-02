package com.audiopile.app.audio.eq;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable snapshot of every equalizer control for one output profile.
 * The audio thread reads it lock-free; UI edits produce new instances via with* methods.
 */
public record EqSettings(boolean enabled, List<EqBand> bands, boolean autoPreamp, double preampDb,
                         double bassDb, double trebleDb, double loudnessDb, double balance, double width,
                         double crossfeed, boolean limiter, String presetName) {
    public static final int MAX_BANDS = 32;
    public static final double MIN_PREAMP_DB = -24, MAX_PREAMP_DB = 12;
    public static final double MAX_TONE_DB = 12, MAX_LOUDNESS_DB = 12;
    public static final double MAX_WIDTH = 2;

    public EqSettings {
        bands = List.copyOf(bands.size() > MAX_BANDS ? bands.subList(0, MAX_BANDS) : bands);
        preampDb = EqBand.clamp(preampDb, MIN_PREAMP_DB, MAX_PREAMP_DB);
        bassDb = EqBand.clamp(bassDb, -MAX_TONE_DB, MAX_TONE_DB);
        trebleDb = EqBand.clamp(trebleDb, -MAX_TONE_DB, MAX_TONE_DB);
        loudnessDb = EqBand.clamp(loudnessDb, 0, MAX_LOUDNESS_DB);
        balance = EqBand.clamp(balance, -1, 1);
        width = EqBand.clamp(width, 0, MAX_WIDTH);
        crossfeed = EqBand.clamp(crossfeed, 0, 1);
    }

    /** Disabled, flat 10-band graphic EQ with automatic volume and the limiter on. */
    public static EqSettings defaults() {
        return new EqSettings(false, EqPresets.FLAT.bands(), true, 0, 0, 0, 0, 0, 1, 0, true,
                EqPresets.FLAT.name());
    }

    public EqSettings withEnabled(boolean value) {
        return new EqSettings(value, bands, autoPreamp, preampDb, bassDb, trebleDb, loudnessDb, balance, width,
                crossfeed, limiter, presetName);
    }

    /** Replace all bands; a manual edit clears the preset name so the UI shows "Custom". */
    public EqSettings withBands(List<EqBand> value) {
        return new EqSettings(enabled, value, autoPreamp, preampDb, bassDb, trebleDb, loudnessDb, balance, width,
                crossfeed, limiter, null);
    }

    public EqSettings withBand(int index, EqBand band) {
        List<EqBand> next = new ArrayList<>(bands);
        next.set(index, band);
        return withBands(next);
    }

    public EqSettings withPreamp(boolean auto, double db) {
        return new EqSettings(enabled, bands, auto, db, bassDb, trebleDb, loudnessDb, balance, width, crossfeed,
                limiter, presetName);
    }

    public EqSettings withTone(double bass, double treble, double loudness) {
        return new EqSettings(enabled, bands, autoPreamp, preampDb, bass, treble, loudness, balance, width,
                crossfeed, limiter, presetName);
    }

    public EqSettings withStereo(double balanceValue, double widthValue, double crossfeedValue) {
        return new EqSettings(enabled, bands, autoPreamp, preampDb, bassDb, trebleDb, loudnessDb, balanceValue,
                widthValue, crossfeedValue, limiter, presetName);
    }

    public EqSettings withLimiter(boolean value) {
        return new EqSettings(enabled, bands, autoPreamp, preampDb, bassDb, trebleDb, loudnessDb, balance, width,
                crossfeed, value, presetName);
    }

    /** Whether the limiter runs: automatic volume relies on it, so the switch only applies without it. */
    public boolean limiterActive() {
        return limiter || autoPreamp;
    }

    /** Record which preset the current bands came from (null shows as "Custom"). */
    public EqSettings withPresetName(String value) {
        return new EqSettings(enabled, bands, autoPreamp, preampDb, bassDb, trebleDb, loudnessDb, balance, width,
                crossfeed, limiter, value);
    }

    /** Load a preset's bands and preamp, keeping tone, stereo and limiter choices. */
    public EqSettings withPreset(EqPreset preset) {
        boolean auto = preset.preampDb() == null;
        return new EqSettings(true, preset.bands(), auto, auto ? preampDb : preset.preampDb(), bassDb, trebleDb,
                loudnessDb, balance, width, crossfeed, limiter, preset.name());
    }
}
