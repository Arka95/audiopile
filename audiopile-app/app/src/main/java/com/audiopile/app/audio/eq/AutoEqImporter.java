package com.audiopile.app.audio.eq;

import com.audiopile.app.audio.dsp.FilterType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parses AutoEQ / Equalizer APO parametric text ("Preamp: -6 dB", "Filter 1: ON PK Fc 105 Hz Gain 5 dB Q 0.7")
 * into an {@link EqPreset}. Unknown lines are ignored; files without filters are rejected.
 */
public final class AutoEqImporter {
    private static final double DEFAULT_SHELF_Q = 0.707;
    private static final Map<String, FilterType> TYPES = Map.ofEntries(
            Map.entry("PK", FilterType.PEAK), Map.entry("PEQ", FilterType.PEAK),
            Map.entry("LS", FilterType.LOW_SHELF), Map.entry("LSC", FilterType.LOW_SHELF),
            Map.entry("LSQ", FilterType.LOW_SHELF), Map.entry("HS", FilterType.HIGH_SHELF),
            Map.entry("HSC", FilterType.HIGH_SHELF), Map.entry("HSQ", FilterType.HIGH_SHELF),
            Map.entry("LP", FilterType.LOW_PASS), Map.entry("LPQ", FilterType.LOW_PASS),
            Map.entry("HP", FilterType.HIGH_PASS), Map.entry("HPQ", FilterType.HIGH_PASS),
            Map.entry("NO", FilterType.NOTCH), Map.entry("BP", FilterType.BAND_PASS));

    private AutoEqImporter() {}

    /**
     * Read every "Filter" line and an optional "Preamp" line.
     * @throws IllegalArgumentException when no usable filter is present.
     */
    public static EqPreset parse(String name, String text) {
        List<EqBand> bands = new ArrayList<>();
        Double preamp = null;
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.startsWith("preamp")) {
                preamp = number(line.substring(line.indexOf(':') + 1).trim().split("\\s+")[0]);
            } else if (lower.startsWith("filter") && line.contains(":")) {
                EqBand band = parseFilter(line.substring(line.indexOf(':') + 1).trim().split("\\s+"));
                if (band != null && bands.size() < EqSettings.MAX_BANDS) bands.add(band);
            }
        }
        if (bands.isEmpty()) throw new IllegalArgumentException("No parametric filters found.");
        return new EqPreset(name, bands, preamp, false);
    }

    private static EqBand parseFilter(String[] tokens) {
        if (tokens.length < 2) return null;
        boolean enabled = tokens[0].equalsIgnoreCase("ON");
        FilterType type = TYPES.get(tokens[1].toUpperCase(Locale.ROOT));
        Double frequency = valueAfter(tokens, "Fc");
        if (type == null || frequency == null) return null;
        Double gain = valueAfter(tokens, "Gain");
        Double q = valueAfter(tokens, "Q");
        boolean shelf = type == FilterType.LOW_SHELF || type == FilterType.HIGH_SHELF;
        double quality = q != null ? q : shelf ? DEFAULT_SHELF_Q : 1.0;
        return new EqBand(type, frequency, gain == null ? 0 : gain, quality, enabled);
    }

    private static Double valueAfter(String[] tokens, String key) {
        for (int i = 0; i < tokens.length - 1; i++) {
            if (tokens[i].equalsIgnoreCase(key)) return number(tokens[i + 1]);
        }
        return null;
    }

    private static Double number(String token) {
        try {
            return Double.parseDouble(token.replace(",", "."));
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
