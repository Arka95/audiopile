package com.audiopile.core.library;

import com.audiopile.core.model.PlaylistEntry;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;
/**
 * Reads and writes extended M3U playlist text while preserving everything it does not understand.
 *
 * <p>Directive lines ({@code #...}) that precede an entry stay attached to that entry, so other tools' extras
 * survive a rewrite; playlist-level directives before the first entry and after the last are kept as leading and
 * trailing text. Audiopile's own {@code #AUDIOPILE-KEY:} directive records which store track occurrence an entry
 * came from. The codec works on {@link Reader}/{@link Writer} only, so it has no storage dependency; instances
 * are stateless and thread-safe.
 */
public final class M3uCodec {
    private static final String HEADER = "#EXTM3U";
    private static final String EXTINF_PREFIX = "#EXTINF:";
    private static final String IMPORT_PREFIX = "#AUDIOPILE-KEY:";

    /**
     * A parsed playlist file.
     *
     * @param header the {@code #EXTM3U} line exactly as read (it may carry extra attributes)
     * @param leadingDirectives playlist-level directive lines before the first entry
     * @param entries the entries in file order
     * @param trailingDirectives directive lines after the last entry that belong to no entry
     */
    public record Document(String header, List<String> leadingDirectives, List<PlaylistEntry> entries,
                           List<String> trailingDirectives) {
        /** Copies the lists so a document is immutable. */
        public Document {
            leadingDirectives = List.copyOf(leadingDirectives);
            entries = List.copyOf(entries);
            trailingDirectives = List.copyOf(trailingDirectives);
        }

        /** Returns a document with new entries and the same header, leading and trailing directives. */
        public Document withEntries(List<PlaylistEntry> updated) {
            return new Document(header, leadingDirectives, updated, trailingDirectives);
        }
    }

    /** Reads only the entries of a playlist, as a mutable list; for the full document including directives use {@link #readDocument}. */
    public List<PlaylistEntry> read(Reader source) throws IOException {
        return new ArrayList<>(readDocument(source).entries());
    }

    /**
     * Parses M3U text line by line in one pass. Blank lines and a leading byte-order mark are ignored; the first
     * {@code #EXTM3U} line is the header; {@code #EXTINF} and {@code #AUDIOPILE-KEY} lines set the next entry's
     * duration, artist and title and its import key; other {@code #} lines are collected and attached to the next
     * entry (or kept as leading directives if no entry has started); any other line is an entry path that closes
     * the pending group. Directives left over after the last path become trailing directives.
     */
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

    /** Writes a fresh playlist containing only these entries, with the standard header and no extra directives. */
    public void write(Writer destination, List<PlaylistEntry> entries) throws IOException {
        writeDocument(destination, newDocument(entries));
    }

    /** Wraps entries in a document with the standard header and no extra directives. */
    public static Document newDocument(List<PlaylistEntry> entries) {
        return new Document(HEADER, List.of(), entries, List.of());
    }

    /**
     * Writes the document: header, leading directives, each entry (its own directives, then the path), then
     * trailing directives. Original directives are retained while membership and import keys reflect the
     * entries as they are now. Flushes but does not close the writer.
     *
     * @throws IOException if the header or a directive is malformed, an entry path is blank or multi-line, or writing fails
     */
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

    /**
     * Writes one entry. The import key line is written once, at the position of the entry's last existing key
     * directive (or first, if it had none) with the entry's current key; stale duplicate key lines are dropped,
     * and an entry with no key writes none. An {@code #EXTINF} line is generated from the entry's metadata only
     * when the preserved directives do not already contain one.
     */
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

    /** Writes the {@code #AUDIOPILE-KEY:} line for the entry's import key; writes nothing when the key is blank and rejects keys containing line breaks, which would corrupt the file. */
    private static void writeImportKey(BufferedWriter writer, PlaylistEntry entry) throws IOException {
        if (entry.getImportKey().isBlank()) return;
        if (entry.getImportKey().contains("\n") || entry.getImportKey().contains("\r")) {
            throw new IOException("Invalid import attribution.");
        }
        writer.write(IMPORT_PREFIX);
        writer.write(entry.getImportKey());
        writer.newLine();
    }

    /** Writes one preserved directive line; it must start with {@code #} and be a single line, so a stored directive can never inject a path or extra lines. */
    private static void writeDirective(BufferedWriter writer, String line) throws IOException {
        if (!line.trim().startsWith("#") || line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
            throw new IOException("Invalid M3U directive.");
        }
        writer.write(line);
        writer.newLine();
    }

    /** Accepts {@code #EXTM3U} (any case) alone or followed by whitespace and attributes, but not longer words such as {@code #EXTM3UX}. */
    private static boolean isHeader(String line) {
        return line.regionMatches(true, 0, HEADER, 0, HEADER.length())
                && (line.length() == HEADER.length() || Character.isWhitespace(line.charAt(HEADER.length())));
    }

    /**
     * Parses an {@code #EXTINF:<seconds>[ attributes],<label>} line. The duration is the leading number before
     * any whitespace or comma (-1 if it is not a number, which real-world files contain); a label of the form
     * {@code Artist - Title} is split on the first {@code " - "}, otherwise the whole label is the title.
     */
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

    /** Rejects blank paths and paths containing line breaks, because a path is written as a whole line. */
    private static void validatePath(String path) throws IOException {
        if (path.isBlank() || path.indexOf('\n') >= 0 || path.indexOf('\r') >= 0) {
            throw new IOException("Playlist entry contains an invalid path");
        }
    }

    /** Parsed result of one {@code #EXTINF} line; a plain holder used only while reading. */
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
