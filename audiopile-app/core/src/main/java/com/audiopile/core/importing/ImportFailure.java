package com.audiopile.core.importing;

import java.io.IOException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/** Classified operation failure retaining an available HTTP/process return code. */
public final class ImportFailure extends IOException {
    public enum Code {
        NO_MATCH, INVALID_SOURCE, AUTH_REQUIRED, ACCESS_DENIED, RATE_LIMITED,
        TRANSIENT, FILE_LOCKED, TOOL_MISSING, INVALID_INPUT, STORAGE, SOURCE_UNAVAILABLE,
        SOURCE_FORMAT_CHANGED, SOURCE_INCOMPLETE, DRIVE_STORE_INVALID, DRIVE_STORE_CHANGED,
        DRIVE_STORE_CONFLICT, UNKNOWN;

        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Code code;
    private final int returnCode;

    public ImportFailure(Code code, int returnCode, String safeMessage) {
        super(safeMessage);
        this.code = code;
        this.returnCode = returnCode;
    }

    public Code code() { return code; }
    public int returnCode() { return returnCode; }

    public static ImportFailure sourceUnavailable(String safeMessage) {
        return new ImportFailure(Code.SOURCE_UNAVAILABLE, -1, safeMessage);
    }

    public static ImportFailure sourceFormatChanged(String safeMessage) {
        return new ImportFailure(Code.SOURCE_FORMAT_CHANGED, -1, safeMessage);
    }

    public static ImportFailure sourceIncomplete(String safeMessage) {
        return new ImportFailure(Code.SOURCE_INCOMPLETE, -1, safeMessage);
    }

    private static final Pattern HTTP_STATUS = Pattern.compile("\\bhttp(?: error)?\\s+(\\d{3})\\b");

    /** Translate extractor and network errors without persisting raw command output.
     * Unknown failures remain terminal.
     */
    public static ImportFailure classify(Throwable error) {
        if (error instanceof ImportFailure failure) {
            return failure;
        }
        String text = String.valueOf(error.getMessage()).toLowerCase(Locale.ROOT);
        Matcher http = HTTP_STATUS.matcher(text);
        int status = http.find() ? Integer.parseInt(http.group(1)) : -1;
        Code code;
        if (status == 401 || text.contains("confirm your age") || text.contains("sign in")) {
            code = Code.AUTH_REQUIRED;
        } else if (status == 429 || text.contains("too many requests")) {
            code = Code.RATE_LIMITED;
        } else if (status == 403 || text.contains("private video")) {
            code = Code.ACCESS_DENIED;
        } else if (text.contains("unable to obtain file audio codec")
                || text.contains("moov atom not found")
                || text.contains("invalid data found when processing input")) {
            code = Code.INVALID_SOURCE;
        } else if (text.contains("ffmpeg not found") || text.contains("no such file or directory")
                || text.contains("failed to initialize") || text.contains("cannot execute")) {
            code = Code.TOOL_MISSING;
        } else if (status == 408 || status == 500 || status == 502 || status == 503 || status == 504
                || error instanceof java.net.SocketTimeoutException
                || text.contains("timed out") || text.contains("connection reset")
                || text.contains("temporary failure") || text.contains("unable to resolve host")) {
            code = Code.TRANSIENT;
        } else if (error instanceof IllegalArgumentException
                || text.contains("no such option:") || text.contains("unrecognized arguments:")) {
            code = Code.INVALID_INPUT;
        } else if (error instanceof IOException || error instanceof SecurityException) {
            code = Code.STORAGE;
        } else {
            code = Code.UNKNOWN;
        }
        return new ImportFailure(code, status, "Operation failed: " + code.value() + '.');
    }
}
