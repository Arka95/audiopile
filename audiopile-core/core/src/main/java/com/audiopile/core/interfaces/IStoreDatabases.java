package com.audiopile.core.interfaces;

import java.io.IOException;

/**
 * Opens the named SQLite database a host keeps for one of core's side databases (import staging, performance stats).
 *
 * <p>Implemented by each host (the command-line host keeps one file per name in a directory). Names are
 * chosen by core. {@code open} blocks on file I/O and may be called from any import thread; each call returns an
 * independent connection that the caller closes.
 */
public interface IStoreDatabases {
    /** Opens the database, creating an empty file when it does not exist; the caller owns and closes the result. */
    ISqlDatabase open(String name) throws IOException;
}
