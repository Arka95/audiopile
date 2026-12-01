package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistEntry;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

/** Reads and writes UTF-8 extended M3U while preserving order and useful EXTINF metadata. */
public final class M3uCodec {
    private static final String HEADER = "#EXTM3U";
    private static final String EXTINF_PREFIX = "#EXTINF:";
    private static final String IMPORT_PREFIX = "#AUDIOPILE-KEY:";

    public List<PlaylistEntry> read(Reader source) throws IOException {
        BufferedReader reader = source instanceof BufferedReader
                ? (BufferedReader) source
                : new BufferedReader(source);
        List<PlaylistEntry> entries = new ArrayList<>();
        ExtendedInfo pendingInfo = null;
        String pendingKey = "";
        String line;
        boolean firstLine = true;
        while ((line = reader.readLine()) != null) {
            if (firstLine && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            firstLine = false;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.regionMatches(true, 0, EXTINF_PREFIX, 0, EXTINF_PREFIX.length())) {
                pendingInfo = parseExtendedInfo(trimmed);
                continue;
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith(IMPORT_PREFIX)) pendingKey = trimmed.substring(IMPORT_PREFIX.length());
                continue;
            }

            if (pendingInfo == null) {
                entries.add(new PlaylistEntry(trimmed, "", "", -1, pendingKey));
            } else {
                entries.add(new PlaylistEntry(
                        trimmed,
                        pendingInfo.title,
                        pendingInfo.artist,
                        pendingInfo.durationSeconds, pendingKey));
                pendingInfo = null;
            }
            pendingKey = "";
        }
        return entries;
    }

    public void write(Writer destination, List<PlaylistEntry> entries) throws IOException {
        BufferedWriter writer = destination instanceof BufferedWriter
                ? (BufferedWriter) destination
                : new BufferedWriter(destination);
        writer.write(HEADER);
        writer.newLine();
        for (PlaylistEntry entry : entries) {
            validatePath(entry.getPath());
            if (!entry.getImportKey().isBlank()) {
                if (entry.getImportKey().contains("\n") || entry.getImportKey().contains("\r")) {
                    throw new IOException("Invalid import attribution.");
                }
                writer.write(IMPORT_PREFIX);
                writer.write(entry.getImportKey());
                writer.newLine();
            }
            writer.write(EXTINF_PREFIX);
            writer.write(Long.toString(entry.getDurationSeconds()));
            writer.write(',');
            writer.write(entry.getExtendedTitle().replace('\n', ' ').replace('\r', ' '));
            writer.newLine();
            writer.write(entry.getPath());
            writer.newLine();
        }
        writer.flush();
    }

    private static ExtendedInfo parseExtendedInfo(String line) {
        String value = line.substring(EXTINF_PREFIX.length());
        int comma = value.indexOf(',');
        String durationValue = comma >= 0 ? value.substring(0, comma).trim() : value.trim();
        String label = comma >= 0 ? value.substring(comma + 1).trim() : "";
        long duration = -1L;
        try {
            duration = Long.parseLong(durationValue);
        } catch (NumberFormatException ignored) {
            // Unknown duration is valid in real-world M3U files.
        }

        String artist = "";
        String title = label;
        int separator = label.indexOf(" - ");
        if (separator > 0 && separator < label.length() - 3) {
            artist = label.substring(0, separator).trim();
            title = label.substring(separator + 3).trim();
        }
        return new ExtendedInfo(duration, artist, title);
    }

    private static void validatePath(String path) throws IOException {
        if (path.isBlank() || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
            throw new IOException("Playlist entry contains an invalid path");
        }
    }

    private static final class ExtendedInfo {
        private final long durationSeconds;
        private final String artist;
        private final String title;

        private ExtendedInfo(long durationSeconds, String artist, String title) {
            this.durationSeconds = durationSeconds;
            this.artist = artist;
            this.title = title;
        }
    }
}
