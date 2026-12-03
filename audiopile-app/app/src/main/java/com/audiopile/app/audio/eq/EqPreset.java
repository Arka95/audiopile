package com.audiopile.app.audio.eq;

import java.util.List;

/**
 * Named band set that can be applied to any output profile.
 * A null preamp means "use automatic headroom"; AutoEQ imports carry an explicit value.
 */
public record EqPreset(String name, List<EqBand> bands, Double preampDb, boolean builtIn) {
    public EqPreset {
        name = name == null || name.isBlank() ? "Preset" : name.trim();
        bands = List.copyOf(bands);
    }
}
