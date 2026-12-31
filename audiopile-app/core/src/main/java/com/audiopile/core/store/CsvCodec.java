package com.audiopile.core.store;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * Reads and writes the UTF-8 CSV text used by the portable store files and the blacklist.
 *
 * <p>Reading accepts a leading byte-order mark, quoted cells with embedded commas, doubled quotes and newlines,
 * and either CRLF or LF row ends. Writing always emits a BOM (so spreadsheet tools detect UTF-8), CRLF row ends
 * and quotes only cells that need it. Static and stateless; no file access.
 */
public final class CsvCodec {
    private CsvCodec() {}

    /** Reads CSV text with no required columns; see {@link #read(String, List)}. */
    public static List<Map<String, String>> read(String text) throws IOException {
        return read(text, List.of());
    }

    /**
     * Parses CSV text into one header-name to cell map per data row, in file order. Empty text gives an empty list.
     * Blank lines are skipped.
     *
     * @param required headers that must be present; extra columns are kept, so files with newer columns still load
     * @throws IOException on a missing or duplicated header, a row with the wrong number of cells, or an unterminated quote
     */
    public static List<Map<String, String>> read(String text, List<String> required) throws IOException {
        List<List<String>> records = records(text.startsWith("\uFEFF") ? text.substring(1) : text);
        List<Map<String, String>> output = new ArrayList<>();
        if (records.isEmpty()) {
            return output;
        }
        List<String> headers = records.get(0);
        if (!headers.containsAll(required) || new java.util.HashSet<>(headers).size() != headers.size()) {
            throw new IOException("CSV headers are missing or duplicated.");
        }
        for (int index = 1; index < records.size(); index++) {
            List<String> cells = records.get(index);
            if (cells.size() == 1 && cells.get(0).isEmpty()) {
                continue;
            }
            if (cells.size() != headers.size()) {
                throw new IOException("CSV row has an unexpected number of columns.");
            }
            Map<String, String> row = new LinkedHashMap<>();
            for (int column = 0; column < headers.size(); column++) {
                row.put(headers.get(column), cells.get(column));
            }
            output.add(row);
        }
        return output;
    }

    /** Renders the header line and rows in the given column order; a column missing from a row becomes an empty cell, and keys not in {@code columns} are dropped. */
    public static String write(List<String> columns, List<Map<String, String>> rows) {
        StringBuilder text = new StringBuilder("\uFEFF");
        append(text, columns);
        for (Map<String, String> row : rows) {
            List<String> values = new ArrayList<>();
            for (String column : columns) {
                values.add(row.getOrDefault(column, ""));
            }
            append(text, values);
        }
        return text.toString();
    }

    /**
     * Splits text into records of cells with a single-pass state machine: a quote toggles the quoted state
     * (a doubled quote inside quotes is a literal quote), and commas or line ends split cells and records
     * only outside quotes. CRLF counts as one line end.
     */
    private static List<List<String>> records(String text) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (character == '"') {
                if (quoted && index + 1 < text.length() && text.charAt(index + 1) == '"') {
                    cell.append('"');
                    index++;
                } else {
                    quoted = !quoted;
                }
            } else if (!quoted && (character == ',' || character == '\r' || character == '\n')) {
                row.add(cell.toString());
                cell.setLength(0);
                if (character != ',') {
                    rows.add(row);
                    row = new ArrayList<>();
                    if (character == '\r' && index + 1 < text.length() && text.charAt(index + 1) == '\n') {
                        index++;
                    }
                }
            } else {
                cell.append(character);
            }
        }
        if (quoted) {
            throw new IOException("CSV contains an unterminated quoted field.");
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    /** Appends one CRLF-terminated record, wrapping a cell in quotes (and doubling its quotes) only when it contains a comma, quote or line break. */
    private static void append(StringBuilder text, List<String> cells) {
        for (int index = 0; index < cells.size(); index++) {
            if (index > 0) {
                text.append(',');
            }
            String cell = cells.get(index);
            if (cell.indexOf(',') >= 0 || cell.indexOf('"') >= 0 || cell.indexOf('\n') >= 0 || cell.indexOf('\r') >= 0) {
                text.append('"').append(cell.replace("\"", "\"\"")).append('"');
            } else {
                text.append(cell);
            }
        }
        text.append("\r\n");
    }
}
