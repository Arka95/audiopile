package com.audiopile.core.stats;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * The stored description of the failure that ended a job: the exception class and the complete stack trace as
 * text, including the messages of the exception and every cause and suppressed exception. It is a developer
 * diagnostic stored only when the performance stats developer option is on; it is kept in the stats database
 * and never shown to the user.
 *
 * @param exceptionClass fully qualified class name of the top-level exception, empty when there was no failure
 * @param text the full stack trace, empty when there was no failure
 */
public record FailureTrace(String exceptionClass, String text) {
    /** The trace of a job that did not fail. */
    public static final FailureTrace NONE = new FailureTrace("", "");

    /** Captures the class name and the complete {@link Throwable#printStackTrace} output of {@code failure}. */
    public static FailureTrace of(Throwable failure) {
        StringWriter text = new StringWriter();
        try (PrintWriter writer = new PrintWriter(text)) {
            failure.printStackTrace(writer);
        }
        return new FailureTrace(failure.getClass().getName(), text.toString());
    }

    /** Whether this describes a failure. */
    public boolean present() { return !exceptionClass.isEmpty(); }
}
