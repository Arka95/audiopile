package com.audiopile.core.interfaces;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * One open SQLite database, supplied by the host platform.
 *
 * <p>Statements use {@code ?} placeholders. All values are exchanged as text, and database errors
 * surface as {@link IOException}.
 *
 * <p>Implemented by each host (the command-line host uses JDBC). The host must make every method safe to call
 * from several threads (calls take turns on one connection), block until the statement finishes, and keep a
 * transaction's statements together on the thread that opened it. Not for UI threads.
 */
public interface ISqlDatabase extends Closeable {
    /** A unit of work that runs inside one transaction. */
    interface IWork<T> {
        /** Runs the statements of the transaction; throwing any exception rolls the whole transaction back. */
        T run() throws IOException;
    }

    /**
     * Runs a SELECT and returns each row as column name to text value.
     *
     * @param arguments values for the {@code ?} placeholders, in order
     * @return the rows in result order; SQL NULL appears as {@code null}
     * @throws IOException if the statement fails
     */
    List<Map<String, String>> query(String sql, String... arguments) throws IOException;

    /**
     * Runs an INSERT, UPDATE, DELETE or schema statement and returns the number of rows changed.
     * Outside {@link #inTransaction} it is committed on its own.
     *
     * @throws IOException if the statement fails
     */
    int update(String sql, String... arguments) throws IOException;

    /**
     * Commits when the work returns and rolls back when it throws. Nested calls join the outer transaction.
     * Only the outermost call commits, so a failure anywhere inside undoes everything.
     *
     * @return what the work returned
     * @throws IOException the work's own failure (after rollback), or the database failure
     */
    <T> T inTransaction(IWork<T> work) throws IOException;

    /** Closes the connection; the host ignores failures because nothing more can be done with it. */
    @Override void close();
}
