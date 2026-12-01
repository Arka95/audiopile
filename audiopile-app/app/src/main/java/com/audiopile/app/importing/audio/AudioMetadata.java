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
        Tags tags = new Tags(track.title(), track.artist(), track.album(), track.songId(), url);
        switch (AudioFormat.fromFilename(file.getName())) {
            case M4A -> Mp4AudioMetadata.write(file, tags);
            case WEBM -> WebmAudioMetadata.write(file, tags);
        }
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
