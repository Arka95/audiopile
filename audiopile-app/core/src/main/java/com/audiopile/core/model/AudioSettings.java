package com.audiopile.core.model;

import java.util.List;
import java.util.Objects;
/**
 * Immutable per-job audio and optional cover art preferences, independent of host storage.
 *
 * @param format container to download; the source audio is never transcoded
 * @param bitrateKbps preferred bitrate, one of {@link #BITRATES}
 * @param downloadCoverArt whether to also fetch and embed cover art
 */
public record AudioSettings(AudioFormat format, int bitrateKbps, boolean downloadCoverArt) {
    /** Bitrates (kbps) the user may choose from. */
    public static final List<Integer> BITRATES = List.of(96, 128, 160, 192, 256, 320);
    /** Bitrate (kbps) used when a saved value is not one of {@link #BITRATES}. */
    public static final int DEFAULT_BITRATE = 192;

    /** Creates settings with cover art disabled. */
    public AudioSettings(AudioFormat format, int bitrateKbps) {
        this(format, bitrateKbps, false);
    }

    /** Validates the settings: a format is required and the bitrate must be one of {@link #BITRATES}; otherwise throws {@link IllegalArgumentException}. */
    public AudioSettings {
        Objects.requireNonNull(format);
        if (!BITRATES.contains(bitrateKbps)) throw new IllegalArgumentException("Unsupported preferred bitrate.");
    }

    public static AudioSettings restore(String extension, int bitrate) {
        return restore(extension, bitrate, false);
    }

    /** Rebuilds settings from saved values leniently: an unknown extension becomes M4A and an unsupported bitrate becomes the default, so stored values never make loading fail. */
    public static AudioSettings restore(String extension, int bitrate, boolean downloadCoverArt) {
        return new AudioSettings(AudioFormat.restore(extension),
                BITRATES.contains(bitrate) ? bitrate : DEFAULT_BITRATE, downloadCoverArt);
    }
}
