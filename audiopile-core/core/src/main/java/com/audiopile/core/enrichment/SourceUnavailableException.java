package com.audiopile.core.enrichment;

/** The music catalogue cannot answer, so looking up more audio in this run is pointless. */
public final class SourceUnavailableException extends Exception {
    /** Why the catalogue could not be used. */
    public enum Reason { OFFLINE, REFUSED, BUSY, UNREADABLE }

    private final Reason reason;

    /** Records the reason and, when there is one, the underlying failure. */
    SourceUnavailableException(Reason reason, Throwable cause) {
        super("The music catalogue is unavailable: " + reason, cause);
        this.reason = reason;
    }

    /** Returns why the catalogue could not be used. */
    public Reason reason() { return reason; }
}
