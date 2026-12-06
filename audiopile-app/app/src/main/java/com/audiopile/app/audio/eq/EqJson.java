package com.audiopile.app.audio.eq;

import com.audiopile.app.audio.dsp.FilterType;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * JSON persistence for equalizer profiles and user presets.
 * Unknown or damaged fields fall back to defaults so a bad save never breaks playback.
 */
public final class EqJson {
    /** Everything the equalizer persists: per-output toggle, profiles and custom presets. */
    public record Snapshot(boolean perOutput, Map<OutputRoute, EqSettings> profiles, List<EqPreset> presets) {
        public Snapshot {
            profiles = Map.copyOf(profiles);
            presets = List.copyOf(presets);
        }

        public static Snapshot empty() {
            return new Snapshot(true, Map.of(), List.of());
        }
    }

    private EqJson() {}

    public static String encode(Snapshot snapshot) {
        try {
            JSONObject profiles = new JSONObject();
            for (var entry : snapshot.profiles().entrySet()) profiles.put(entry.getKey().name(), settings(entry.getValue()));
            JSONArray presets = new JSONArray();
            for (EqPreset preset : snapshot.presets()) presets.put(preset(preset));
            return new JSONObject().put("perOutput", snapshot.perOutput()).put("profiles", profiles)
                    .put("presets", presets).toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Decode a saved snapshot; returns an empty snapshot for missing or corrupt data. */
    public static Snapshot decode(String text) {
        if (text == null || text.isBlank()) return Snapshot.empty();
        try {
            JSONObject root = new JSONObject(text);
            Map<OutputRoute, EqSettings> profiles = new EnumMap<>(OutputRoute.class);
            JSONObject saved = root.optJSONObject("profiles");
            if (saved != null) {
                for (OutputRoute route : OutputRoute.values()) {
                    JSONObject value = saved.optJSONObject(route.name());
                    if (value != null) profiles.put(route, settings(value));
                }
            }
            List<EqPreset> presets = new ArrayList<>();
            JSONArray list = root.optJSONArray("presets");
            for (int i = 0; list != null && i < list.length(); i++) presets.add(preset(list.getJSONObject(i)));
            return new Snapshot(root.optBoolean("perOutput", true), profiles, presets);
        } catch (JSONException corrupt) {
            return Snapshot.empty();
        }
    }

    private static JSONObject settings(EqSettings s) throws JSONException {
        return new JSONObject().put("enabled", s.enabled()).put("bands", bands(s.bands()))
                .put("autoPreamp", s.autoPreamp()).put("preampDb", s.preampDb()).put("bassDb", s.bassDb())
                .put("trebleDb", s.trebleDb()).put("loudnessDb", s.loudnessDb()).put("balance", s.balance())
                .put("width", s.width()).put("crossfeed", s.crossfeed()).put("limiter", s.limiter())
                .put("presetName", s.presetName() == null ? JSONObject.NULL : s.presetName());
    }

    private static EqSettings settings(JSONObject o) throws JSONException {
        EqSettings d = EqSettings.defaults();
        JSONArray bands = o.optJSONArray("bands");
        return new EqSettings(o.optBoolean("enabled", d.enabled()), bands == null ? d.bands() : bands(bands),
                o.optBoolean("autoPreamp", true), o.optDouble("preampDb", 0), o.optDouble("bassDb", 0),
                o.optDouble("trebleDb", 0), o.optDouble("loudnessDb", 0), o.optDouble("balance", 0),
                o.optDouble("width", 1), o.optDouble("crossfeed", 0), o.optBoolean("limiter", true),
                o.isNull("presetName") ? null : o.optString("presetName", null));
    }

    private static JSONObject preset(EqPreset p) throws JSONException {
        return new JSONObject().put("name", p.name()).put("bands", bands(p.bands()))
                .put("preampDb", p.preampDb() == null ? JSONObject.NULL : p.preampDb());
    }

    private static EqPreset preset(JSONObject o) throws JSONException {
        Double preamp = o.isNull("preampDb") ? null : o.optDouble("preampDb", 0);
        return new EqPreset(o.optString("name"), bands(o.getJSONArray("bands")), preamp, false);
    }

    private static JSONArray bands(List<EqBand> bands) throws JSONException {
        JSONArray array = new JSONArray();
        for (EqBand b : bands) {
            array.put(new JSONObject().put("type", b.type().name()).put("frequencyHz", b.frequencyHz())
                    .put("gainDb", b.gainDb()).put("q", b.q()).put("enabled", b.enabled()));
        }
        return array;
    }

    private static List<EqBand> bands(JSONArray array) throws JSONException {
        List<EqBand> bands = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            JSONObject b = array.getJSONObject(i);
            FilterType type;
            try {
                type = FilterType.valueOf(b.optString("type", FilterType.PEAK.name()));
            } catch (IllegalArgumentException unknown) {
                type = FilterType.PEAK;
            }
            bands.add(new EqBand(type, b.optDouble("frequencyHz", 1000), b.optDouble("gainDb", 0),
                    b.optDouble("q", 1), b.optBoolean("enabled", true)));
        }
        return bands;
    }
}
