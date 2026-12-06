package com.audiopile.app.audio.dsp;

/**
 * Second-order filter shapes supported by the equalizer.
 * Gain applies to peak and shelf shapes; pass, notch and band-pass shapes ignore it.
 */
public enum FilterType {
    PEAK("PK", true),
    LOW_SHELF("LSC", true),
    HIGH_SHELF("HSC", true),
    LOW_PASS("LP", false),
    HIGH_PASS("HP", false),
    NOTCH("NO", false),
    BAND_PASS("BP", false);

    private final String autoEqCode;
    private final boolean usesGain;

    FilterType(String autoEqCode, boolean usesGain) {
        this.autoEqCode = autoEqCode;
        this.usesGain = usesGain;
    }

    /** Short code used by AutoEQ and Equalizer APO parametric files. */
    public String autoEqCode() { return autoEqCode; }

    /** Whether the gain parameter changes this filter's response. */
    public boolean usesGain() { return usesGain; }
}
