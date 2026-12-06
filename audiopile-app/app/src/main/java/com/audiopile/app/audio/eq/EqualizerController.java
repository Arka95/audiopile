package com.audiopile.app.audio.eq;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;

import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Process-wide owner of equalizer state: per-output profiles, custom presets and the active snapshot.
 * Follows the current audio output, publishes UI state, and persists edits with a short debounce.
 * All mutators must run on the main thread; {@link #active()} is safe from the audio thread.
 */
public final class EqualizerController {
    /** Everything the equalizer screen renders. */
    public record State(OutputRoute route, OutputRoute detectedRoute, EqSettings settings,
                        List<EqPreset> customPresets, boolean perOutput) {}

    private static final String PREFERENCES = "equalizer";
    private static final String KEY_SNAPSHOT = "snapshot";
    private static final long PERSIST_DELAY_MS = 400;

    private final SharedPreferences preferences;
    private final AudioManager audio;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<OutputRoute, EqSettings> profiles = new EnumMap<>(OutputRoute.class);
    private final List<EqPreset> customPresets = new ArrayList<>();
    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final Runnable persist = this::persistNow;
    private boolean perOutput;
    private OutputRoute detected = OutputRoute.SPEAKER;
    private volatile EqSettings active;

    public EqualizerController(Context context) {
        preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
        audio = context.getSystemService(AudioManager.class);
        EqJson.Snapshot saved = EqJson.decode(preferences.getString(KEY_SNAPSHOT, null));
        perOutput = saved.perOutput();
        profiles.putAll(saved.profiles());
        customPresets.addAll(saved.presets());
        detected = detectRoute();
        audio.registerAudioDeviceCallback(new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { onRouteMaybeChanged(); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { onRouteMaybeChanged(); }
        }, main);
        publish();
    }

    /** Settings the audio processor should use right now; read lock-free from the playback thread. */
    public EqSettings active() { return active; }

    public LiveData<State> state() { return state; }

    /** Apply an edit to the profile of the current output and persist it shortly after. */
    public void update(UnaryOperator<EqSettings> change) {
        OutputRoute key = profileKey();
        profiles.put(key, change.apply(current()));
        publishAndPersist();
    }

    public void applyPreset(EqPreset preset) {
        update(settings -> settings.withPreset(preset));
    }

    /** Save the current bands/preamp as a named custom preset, replacing one with the same name. */
    public void savePreset(String name) {
        EqSettings settings = current();
        EqPreset preset = new EqPreset(name, settings.bands(),
                settings.autoPreamp() ? null : settings.preampDb(), false);
        customPresets.removeIf(existing -> existing.name().equalsIgnoreCase(preset.name()));
        customPresets.add(preset);
        profiles.put(profileKey(), settings.withPresetName(preset.name()));
        publishAndPersist();
    }

    public void deletePreset(String name) {
        if (customPresets.removeIf(preset -> preset.name().equals(name))) publishAndPersist();
    }

    /** Switch between one shared profile and separate profiles per output type. */
    public void setPerOutput(boolean value) {
        if (perOutput == value) return;
        EqSettings carried = current();
        perOutput = value;
        profiles.putIfAbsent(profileKey(), carried);
        publishAndPersist();
    }

    private EqSettings current() {
        EqSettings settings = profiles.get(profileKey());
        return settings == null ? EqSettings.defaults() : settings;
    }

    private OutputRoute profileKey() {
        return perOutput ? detected : OutputRoute.ALL;
    }

    private void onRouteMaybeChanged() {
        OutputRoute next = detectRoute();
        if (next != detected) {
            detected = next;
            publish();
        }
    }

    /** Pick the output Android most likely routes media to: USB DAC, then Bluetooth, then wired, else speaker. */
    private OutputRoute detectRoute() {
        boolean usb = false, bluetooth = false, wired = false;
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            switch (device.getType()) {
                case AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET,
                        AudioDeviceInfo.TYPE_USB_ACCESSORY -> usb = true;
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
                        AudioDeviceInfo.TYPE_BLE_SPEAKER -> bluetooth = true;
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> wired = true;
                default -> { }
            }
        }
        return usb ? OutputRoute.USB : bluetooth ? OutputRoute.BLUETOOTH : wired ? OutputRoute.WIRED
                : OutputRoute.SPEAKER;
    }

    private void publish() {
        EqSettings settings = current();
        active = settings;
        state.setValue(new State(profileKey(), detected, settings, List.copyOf(customPresets), perOutput));
    }

    private void publishAndPersist() {
        publish();
        main.removeCallbacks(persist);
        main.postDelayed(persist, PERSIST_DELAY_MS);
    }

    private void persistNow() {
        preferences.edit().putString(KEY_SNAPSHOT,
                EqJson.encode(new EqJson.Snapshot(perOutput, profiles, customPresets))).apply();
    }
}
