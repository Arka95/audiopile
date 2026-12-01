package com.audiopile.app.importing.audio;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Source audio containers supported for direct downloads, without transcoding or renamed codecs. */
public enum AudioFormat {
    M4A("m4a", "audio/mp4"), WEBM("webm", "audio/webm");

    private final String extension;
    private final String mime;

    AudioFormat(String extension, String mime) {
        this.extension = extension;
        this.mime = mime;
    }

    public String extension() { return extension; }
    public String mime() { return mime; }

    public static AudioFormat restore(String extension) {
        return Arrays.stream(values()).filter(format -> format.extension.equals(extension)).findFirst().orElse(M4A);
    }

    public static AudioFormat fromFilename(String name) {
        return Arrays.stream(values()).filter(format -> name.toLowerCase(Locale.ROOT)
                .endsWith("." + format.extension)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported source audio format."));
    }

    /** Choose the highest offered bitrate at/below preference, otherwise the lowest above it.
     * A missing container fails explicitly instead of converting or silently changing extensions.
     */
    public Stream select(List<Stream> streams, int preferredBitrate) {
        List<Stream> candidates = streams.stream().filter(stream -> stream.format() == this).toList();
        return candidates.stream().filter(stream -> stream.bitrateKbps() > 0
                        && stream.bitrateKbps() <= preferredBitrate)
                .max(Comparator.comparingInt(Stream::bitrateKbps))
                .orElseGet(() -> candidates.stream().min(Comparator.comparingInt(stream ->
                        stream.bitrateKbps() > 0 ? stream.bitrateKbps() : Integer.MAX_VALUE))
                        .orElseThrow(() -> new IllegalArgumentException("The selected source format is unavailable.")));
    }

    public record Stream(String url, AudioFormat format, int bitrateKbps) {
        public Stream {
            java.util.Objects.requireNonNull(url);
            java.util.Objects.requireNonNull(format);
        }
    }
}
