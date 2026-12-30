package com.audiopile.core.metadata;

import com.audiopile.core.metadata.Mp3AudioMetadata;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.ProviderTrack;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;
/** Entry point for reading and writing the source-attribution tags and cover art embedded in Audio files.
 * It picks the container-specific implementation (MP4/M4A, WebM or MP3) from the file name, never decodes or
 * re-encodes the encoded sound, and treats unrecognized formats as having no tags.
 * Writing targets M4A and WebM downloads; reading also understands existing portable MP3 tags.
 */
public final class AudioMetadata {
    /** Signals that an Audio container is structurally invalid (for example a malformed box or element). */
    public static final class InvalidAudioException extends IOException {
        public InvalidAudioException(String message) { super(message); }
    }
    /** The attribution stored in an Audio file: title, artist, album, the provider Track id and the source URL; missing values are empty strings. */
    public record Tags(String title, String artist, String album, String trackId, String youtubeUrl) {
        /** Builds Tags from a map keyed by the portable upper-case tag names (TITLE, ARTIST, ALBUM, SONG_ID, YOUTUBE_URL), defaulting absent keys to "". */
        static Tags from(Map<String, String> values) {
            return new Tags(values.getOrDefault("TITLE", ""), values.getOrDefault("ARTIST", ""),
                    values.getOrDefault("ALBUM", ""), values.getOrDefault("SONG_ID", ""),
                    values.getOrDefault("YOUTUBE_URL", ""));
        }
    }

    public static final Tags EMPTY = new Tags("", "", "", "", "");
    private AudioMetadata() {}

    /** Add standard text attribution and portable IDs without decoding or re-encoding media.
     * Only a downloader-owned temporary file is modified, before shared-library publication.
     */
    public static void write(File file, ProviderTrack track, String url) throws IOException {
        write(file, track, url, null);
    }

    /** Embeds source tags and an optional normalized JPEG in a downloader-owned temporary file, dispatching on the
     * file extension via {@link AudioFormat}. WebM retains text tags only because its standard excludes cover art attachments.
     */
    public static void write(File file, ProviderTrack track, String url, byte[] coverArt) throws IOException {
        Tags tags = new Tags(track.title(), track.artist(), track.album(), track.trackId(), url);
        switch (AudioFormat.fromFilename(file.getName())) {
            case M4A -> Mp4AudioMetadata.write(file, tags, coverArt);
            case WEBM -> WebmAudioMetadata.write(file, tags);
        }
    }

    /** Inspect existing M4A or MP3 cover art before fetching an optional replacement.
     * Other containers return empty cover art without attempting an incompatible parser.
     */
    public static byte[] readCoverArt(InputStream input, String path) throws IOException {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".m4a")) return Mp4AudioMetadata.readCoverArt(input);
        if (lower.endsWith(".mp3")) return Mp3AudioMetadata.readCoverArt(input);
        return new byte[0];
    }

    /** True for extensions whose container can hold embedded cover art here (.m4a and .mp3, case-insensitive); .webm cannot. */
    public static boolean supportsCoverArt(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".m4a") || lower.endsWith(".mp3");
    }

    /** Fill missing cover art on a private staging copy without rewriting the existing text tags.
     * Existing embedded cover art and all encoded media bytes are preserved.
     */
    public static void addMissingCoverArt(File file, byte[] coverArt) throws IOException {
        String lower = file.getName().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mp3")) Mp3AudioMetadata.addMissingCoverArt(file, coverArt);
        else if (lower.endsWith(".m4a")) Mp4AudioMetadata.write(file, null, coverArt);
        else throw new IOException("The audio format does not support cover art enrichment.");
    }

    /** Select a bounded container reader by extension, keeping legacy ID3 attribution discoverable.
     * Unrecognized audio retains empty tags and can continue using its filename/playlist label.
     */
    public static Tags read(InputStream input, String path) throws IOException {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".m4a")) return Mp4AudioMetadata.read(input);
        if (lower.endsWith(".webm")) return WebmAudioMetadata.read(input);
        if (lower.endsWith(".mp3")) {
            Mp3AudioMetadata.Tags tags = Mp3AudioMetadata.read(input);
            return new Tags(tags.title(), tags.artist(), tags.album(), tags.trackId(), tags.youtubeUrl());
        }
        return EMPTY;
    }

    /** Advances a stream by exactly {@code bytes}: uses {@code skip} while it makes progress and falls
     * back to a single {@code read} when it returns 0 (some streams do), so a short stream is detected and raises {@link EOFException}.
     */
    static void skip(InputStream input, long bytes) throws IOException {
        while (bytes > 0) {
            long skipped = input.skip(bytes);
            if (skipped > 0) bytes -= skipped;
            else if (input.read() >= 0) bytes--;
            else throw new EOFException("Incomplete audio container.");
        }
    }
}
