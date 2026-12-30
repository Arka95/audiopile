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
 */
public interface ISqlDatabase extends Closeable {
    /** A unit of work that runs inside one transaction. */
    interface IWork<T> {
        T run() throws IOException;
    }

    /** Runs a SELECT and returns each row as column name to text value. */
    List<Map<String, String>> query(String sql, String... arguments) throws IOException;

    /** Runs an INSERT, UPDATE, DELETE or schema statement and returns the number of rows changed. */
    int update(String sql, String... arguments) throws IOException;

    /** Commits when the work returns and rolls back when it throws. Nested calls join the outer transaction. */
    <T> T inTransaction(IWork<T> work) throws IOException;

    @Override void close();
}
