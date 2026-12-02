package com.audiopile.app.importing.audio;

import com.audiopile.app.importing.Mp3Metadata;
import com.audiopile.app.importing.RemoteTrack;

import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.Map;

/** Container-aware source attribution for new audio, with read support for existing portable MP3 tags. */
public final class AudioMetadata {
    static final class InvalidAudioException extends IOException {
        InvalidAudioException(String message) { super(message); }
    }
    public record Tags(String title, String artist, String album, String songId, String youtubeUrl) {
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
    public static void write(File file, RemoteTrack track, String url) throws IOException {
        write(file, track, url, null);
    }

    /** Embed source tags and an optional normalized JPEG in a downloader-owned temporary file.
     * WebM retains text tags because its standard excludes cover attachments.
     */
    public static void write(File file, RemoteTrack track, String url, byte[] artwork) throws IOException {
        Tags tags = new Tags(track.title(), track.artist(), track.album(), track.songId(), url);
        switch (AudioFormat.fromFilename(file.getName())) {
            case M4A -> Mp4AudioMetadata.write(file, tags, artwork);
            case WEBM -> WebmAudioMetadata.write(file, tags);
        }
    }

    /** Inspect existing M4A or MP3 cover data before fetching an optional replacement.
     * Other containers return empty artwork without attempting an incompatible parser.
     */
    public static byte[] readArtwork(InputStream input, String path) throws IOException {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".m4a")) return Mp4AudioMetadata.readArtwork(input);
        if (lower.endsWith(".mp3")) return Mp3Metadata.readArtwork(input);
        return new byte[0];
    }

    public static boolean supportsArtwork(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.endsWith(".m4a") || lower.endsWith(".mp3");
    }

    /** Fill a missing cover on a private staging copy without rewriting the existing text tags.
     * Existing embedded artwork and all encoded media bytes are preserved.
     */
    public static void addMissingArtwork(File file, byte[] artwork) throws IOException {
        String lower = file.getName().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".mp3")) Mp3Metadata.addMissingArtwork(file, artwork);
        else if (lower.endsWith(".m4a")) Mp4AudioMetadata.write(file, null, artwork);
        else throw new IOException("The audio format does not support cover enrichment.");
    }

    /** Select a bounded container reader by extension, keeping legacy ID3 attribution discoverable.
     * Unrecognized audio retains empty tags and can continue using its filename/playlist label.
     */
    public static Tags read(InputStream input, String path) throws IOException {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".m4a")) return Mp4AudioMetadata.read(input);
        if (lower.endsWith(".webm")) return WebmAudioMetadata.read(input);
        if (lower.endsWith(".mp3")) {
            Mp3Metadata.Tags tags = Mp3Metadata.read(input);
            return new Tags(tags.title(), tags.artist(), tags.album(), tags.songId(), tags.youtubeUrl());
        }
        return EMPTY;
    }

    static void skip(InputStream input, long bytes) throws IOException {
        while (bytes > 0) {
            long skipped = input.skip(bytes);
            if (skipped > 0) bytes -= skipped;
            else if (input.read() >= 0) bytes--;
            else throw new EOFException("Incomplete audio container.");
        }
    }
}
