package com.audiopile.core.importing;

import java.io.IOException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/**
 * Exception carrying a classified failure code (see {@code Code}) and, when known, the HTTP status or
 * process return code. Messages are fixed safe text so raw command output, URLs or paths are never
 * persisted or shown. The workflow maps the code to retry strategy and to the error stored per Track.
 */
public final class ImportFailure extends IOException {
    public enum Code {
        NO_MATCH, INVALID_SOURCE, AUTH_REQUIRED, ACCESS_DENIED, RATE_LIMITED,
        TRANSIENT, FILE_LOCKED, TOOL_MISSING, INVALID_INPUT, STORAGE, SOURCE_UNAVAILABLE,
        SOURCE_FORMAT_CHANGED, SOURCE_INCOMPLETE, DRIVE_STORE_INVALID, DRIVE_STORE_CHANGED,
        DRIVE_STORE_CONFLICT, UNKNOWN;

        /** Returns the lower-case code name that is stored with a failed Track and shown to the user. */
        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final Code code;
    private final int returnCode;

    /** Creates a failure with a classified code, a return code (-1 when none) and a message that must contain no raw output. */
    public ImportFailure(Code code, int returnCode, String safeMessage) {
        super(safeMessage);
        this.code = code;
        this.returnCode = returnCode;
    }

    public Code code() { return code; }
    public int returnCode() { return returnCode; }

    /** Creates a SOURCE_UNAVAILABLE failure: the provider page or service could not be read. */
    public static ImportFailure sourceUnavailable(String safeMessage) {
        return new ImportFailure(Code.SOURCE_UNAVAILABLE, -1, safeMessage);
    }

    /** Creates a SOURCE_FORMAT_CHANGED failure: the provider page no longer matches what the parser expects. */
    public static ImportFailure sourceFormatChanged(String safeMessage) {
        return new ImportFailure(Code.SOURCE_FORMAT_CHANGED, -1, safeMessage);
    }

    /** Creates a SOURCE_INCOMPLETE failure: the provider returned only part of the playlist. */
    public static ImportFailure sourceIncomplete(String safeMessage) {
        return new ImportFailure(Code.SOURCE_INCOMPLETE, -1, safeMessage);
    }

    private static final Pattern HTTP_STATUS = Pattern.compile("\\bhttp(?: error)?\\s+(\\d{3})\\b");

    /**
     * Converts any throwable into an {@code ImportFailure} by matching the HTTP status and known
     * phrases in its message (auth, rate limit, access denied, invalid audio, missing tool,
     * transient network), then by exception type; checks run in that priority order. Existing
     * failures pass through, the stored message is a fixed text rather than the raw one, and
     * anything unrecognized becomes the terminal UNKNOWN code.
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
