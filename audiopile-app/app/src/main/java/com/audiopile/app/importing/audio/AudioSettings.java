package com.audiopile.app.importing.audio;

import java.util.List;
import java.util.Objects;

/** Immutable per-job audio and optional artwork preferences, independent of Android storage. */
public record AudioSettings(AudioFormat format, int bitrateKbps, boolean downloadArtwork) {
    public static final List<Integer> BITRATES = List.of(96, 128, 160, 192, 256, 320);
    public static final int DEFAULT_BITRATE = 192;

    public AudioSettings(AudioFormat format, int bitrateKbps) {
        this(format, bitrateKbps, false);
    }

    public AudioSettings {
        Objects.requireNonNull(format);
        if (!BITRATES.contains(bitrateKbps)) throw new IllegalArgumentException("Unsupported preferred bitrate.");
    }

    public static AudioSettings restore(String extension, int bitrate) {
        return restore(extension, bitrate, false);
    }

    public static AudioSettings restore(String extension, int bitrate, boolean downloadArtwork) {
        return new AudioSettings(AudioFormat.restore(extension),
                BITRATES.contains(bitrate) ? bitrate : DEFAULT_BITRATE, downloadArtwork);
    }
}
