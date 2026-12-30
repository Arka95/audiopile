package com.audiopile.core.model;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
/**
 * Source audio containers supported for direct downloads, without transcoding or renamed codecs.
 *
 * <p>Each constant knows its file extension and MIME type and can pick the best matching stream from the
 * streams a source offers. Immutable and thread-safe.
 */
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

    /** Maps a saved extension back to a format, defaulting to {@link #M4A} for unknown or empty values so old or damaged settings still load. */
    public static AudioFormat restore(String extension) {
        return Arrays.stream(values()).filter(format -> format.extension.equals(extension)).findFirst().orElse(M4A);
    }

    /**
     * Detects the format from a file name's extension, case-insensitively.
     *
     * @throws IllegalArgumentException if the extension is not a supported source container
     */
    public static AudioFormat fromFilename(String name) {
        return Arrays.stream(values()).filter(format -> name.toLowerCase(Locale.ROOT)
                .endsWith("." + format.extension)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unsupported source audio format."));
    }

    /**
     * Picks one stream of this container: the highest bitrate at or below {@code preferredBitrate}, otherwise
     * the lowest bitrate above it (streams with unknown bitrate rank last). A missing container fails
     * explicitly instead of converting or silently changing extensions.
     *
     * @throws IllegalArgumentException if no offered stream uses this container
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

    /**
     * One downloadable audio stream offered by a source.
     *
     * @param url address to download from
     * @param format container of the stream
     * @param bitrateKbps bitrate in kilobits per second, or 0 or less when unknown
     */
    public record Stream(String url, AudioFormat format, int bitrateKbps) {
        public Stream {
            java.util.Objects.requireNonNull(url);
            java.util.Objects.requireNonNull(format);
        }
    }
}
