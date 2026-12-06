package com.audiopile.app.data.storage;

import com.audiopile.app.data.model.PlaylistEntry;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

/** Reads and writes extended M3U documents while preserving playlist and song directives. */
public final class M3uCodec {
    private static final String HEADER = "#EXTM3U";
    private static final String EXTINF_PREFIX = "#EXTINF:";
    private static final String IMPORT_PREFIX = "#AUDIOPILE-KEY:";

    public record Document(String header, List<String> leadingDirectives, List<PlaylistEntry> entries,
                           List<String> trailingDirectives) {
        public Document {
            leadingDirectives = List.copyOf(leadingDirectives);
            entries = List.copyOf(entries);
            trailingDirectives = List.copyOf(trailingDirectives);
        }

        /** Replace membership without changing playlist-level and trailing directives. */
        public Document withEntries(List<PlaylistEntry> updated) {
            return new Document(header, leadingDirectives, updated, trailingDirectives);
        }
    }

    public List<PlaylistEntry> read(Reader source) throws IOException {
        return new ArrayList<>(readDocument(source).entries());
    }

    /** Associate directives after an entry marker with that occurrence and retain the surrounding document. */
    public Document readDocument(Reader source) throws IOException {
        BufferedReader reader = source instanceof BufferedReader
                ? (BufferedReader) source
                : new BufferedReader(source);
        List<PlaylistEntry> entries = new ArrayList<>();
        List<String> leading = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        String header = HEADER;
        ExtendedInfo pendingInfo = null;
        String pendingKey = "";
        String line;
        boolean firstLine = true;
        boolean foundHeader = false;
        boolean startedEntry = false;
        while ((line = reader.readLine()) != null) {
            if (firstLine && line.startsWith("\uFEFF")) {
                line = line.substring(1);
            }
            firstLine = false;
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (!foundHeader && entries.isEmpty() && !startedEntry && isHeader(trimmed)) {
                header = line;
                foundHeader = true;
                continue;
            }
            if (trimmed.regionMatches(true, 0, EXTINF_PREFIX, 0, EXTINF_PREFIX.length())) {
                pendingInfo = parseExtendedInfo(trimmed);
                pending.add(line);
                startedEntry = true;
                continue;
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith(IMPORT_PREFIX)) {
                    pendingKey = trimmed.substring(IMPORT_PREFIX.length());
                    pending.add(line);
                    startedEntry = true;
                } else if (entries.isEmpty() && !startedEntry) {
                    leading.add(line);
                } else {
                    pending.add(line);
                }
                continue;
            }

            if (pendingInfo == null) {
                entries.add(new PlaylistEntry(trimmed, "", "", -1, pendingKey, pending));
            } else {
                entries.add(new PlaylistEntry(
                        trimmed,
                        pendingInfo.title,
                        pendingInfo.artist,
                        pendingInfo.durationSeconds, pendingKey, pending));
                pendingInfo = null;
            }
            pendingKey = "";
            pending.clear();
            startedEntry = false;
        }
        return new Document(header, leading, entries, pending);
    }

    public void write(Writer destination, List<PlaylistEntry> entries) throws IOException {
        writeDocument(destination, newDocument(entries));
    }

    static Document newDocument(List<PlaylistEntry> entries) {
        return new Document(HEADER, List.of(), entries, List.of());
    }

    /** Retain original directives while writing updated membership and import attribution. */
    public void writeDocument(Writer destination, Document document) throws IOException {
        BufferedWriter writer = destination instanceof BufferedWriter
                ? (BufferedWriter) destination
                : new BufferedWriter(destination);
        if (!isHeader(document.header().trim())) throw new IOException("Invalid M3U header.");
        writeDirective(writer, document.header());
        for (String line : document.leadingDirectives()) writeDirective(writer, line);
        for (PlaylistEntry entry : document.entries()) writeEntry(writer, entry);
        for (String line : document.trailingDirectives()) writeDirective(writer, line);
        writer.flush();
    }

    private static void writeEntry(BufferedWriter writer, PlaylistEntry entry) throws IOException {
        validatePath(entry.getPath());
        List<String> directives = entry.getM3uDirectives();
        int lastKey = -1;
        boolean hasExtendedInfo = false;
        for (int index = 0; index < directives.size(); index++) {
            String trimmed = directives.get(index).trim();
            if (trimmed.startsWith(IMPORT_PREFIX)) lastKey = index;
            if (trimmed.regionMatches(true, 0, EXTINF_PREFIX, 0, EXTINF_PREFIX.length())) {
                hasExtendedInfo = true;
            }
        }
        if (lastKey < 0) writeImportKey(writer, entry);
        for (int index = 0; index < directives.size(); index++) {
            String line = directives.get(index);
            if (line.trim().startsWith(IMPORT_PREFIX)) {
                if (index == lastKey) writeImportKey(writer, entry);
                else if (!entry.getImportKey().isBlank()) writeDirective(writer, line);
            } else {
                writeDirective(writer, line);
            }
        }
        if (!hasExtendedInfo) {
            writer.write(EXTINF_PREFIX);
            writer.write(Long.toString(entry.getDurationSeconds()));
            writer.write(',');
            writer.write(entry.getExtendedTitle().replace('\n', ' ').replace('\r', ' '));
            writer.newLine();
        }
        writer.write(entry.getPath());
        writer.newLine();
    }

    private static void writeImportKey(BufferedWriter writer, PlaylistEntry entry) throws IOException {
        if (entry.getImportKey().isBlank()) return;
        if (entry.getImportKey().contains("\n") || entry.getImportKey().contains("\r")) {
            throw new IOException("Invalid import attribution.");
        }
        writer.write(IMPORT_PREFIX);
        writer.write(entry.getImportKey());
        writer.newLine();
    }

    private static void writeDirective(BufferedWriter writer, String line) throws IOException {
        if (!line.trim().startsWith("#") || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
            throw new IOException("Invalid M3U directive.");
        }
        writer.write(line);
        writer.newLine();
    }

    private static boolean isHeader(String line) {
        return line.regionMatches(true, 0, HEADER, 0, HEADER.length())
                && (line.length() == HEADER.length() || Character.isWhitespace(line.charAt(HEADER.length())));
    }

    private static ExtendedInfo parseExtendedInfo(String line) {
        String value = line.substring(EXTINF_PREFIX.length());
        int comma = value.indexOf(',');
        String durationValue = comma >= 0 ? value.substring(0, comma).trim() : value.trim();
        int whitespace = 0;
        while (whitespace < durationValue.length()
                && !Character.isWhitespace(durationValue.charAt(whitespace))) whitespace++;
        durationValue = durationValue.substring(0, whitespace);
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
