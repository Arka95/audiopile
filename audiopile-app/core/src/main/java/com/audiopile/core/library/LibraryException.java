package com.audiopile.core.library;
/**
 * Checked exception for library operations that fail for a reason the user can act on, such as an invalid
 * playlist name.
 *
 * <p>The message is written for display to the user. Unexpected storage failures use {@link java.io.IOException}
 * instead.
 */
public final class LibraryException extends Exception {
    /** Creates the exception with a user-readable message. */
    public LibraryException(String message) {
        super(message);
    }

    /** Creates the exception with a user-readable message and the underlying cause. */
    public LibraryException(String message, Throwable cause) {
        super(message, cause);
    }
}
