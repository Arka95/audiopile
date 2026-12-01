package com.audiopile.app.data.catalog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** UTF-8 CSV cell codec supporting Python quoting, BOMs, embedded commas and newlines. */
public final class CsvCodec {
    private CsvCodec() {}

    public static List<Map<String, String>> read(String text) throws IOException {
        return read(text, List.of());
    }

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
