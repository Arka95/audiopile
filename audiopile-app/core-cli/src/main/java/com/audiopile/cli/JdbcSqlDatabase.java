package com.audiopile.cli;

import com.audiopile.core.interfaces.ISqlDatabase;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Command-line implementation of {@link ISqlDatabase} over a single SQLite JDBC connection.
 *
 * <p>Responsible for running parameterized statements with text arguments and results, translating
 * {@link SQLException} into {@link IOException}, and providing nestable transactions. One re-entrant lock
 * serializes every call so threads take turns on the connection; a transaction depth counter makes inner
 * {@code inTransaction} calls join the outermost one, which alone commits or rolls back.
 */
final class JdbcSqlDatabase implements ISqlDatabase {
    private final Connection connection;
    private final ReentrantLock lock = new ReentrantLock();
    private int transactionDepth;

    /** Takes ownership of an already open connection; {@link #close()} closes it. */
    JdbcSqlDatabase(Connection connection) {
        this.connection = connection;
    }

    /** Runs the prepared SELECT under the lock and copies every row into a column-label to text map (SQL NULL becomes {@code null}) before the result set closes. */
    @Override public List<Map<String, String>> query(String sql, String... arguments) throws IOException {
        lock.lock();
        try (PreparedStatement statement = prepare(sql, arguments); ResultSet rows = statement.executeQuery()) {
            ResultSetMetaData columns = rows.getMetaData();
            List<Map<String, String>> result = new ArrayList<>();
            while (rows.next()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int index = 1; index <= columns.getColumnCount(); index++) {
                    row.put(columns.getColumnLabel(index), rows.getString(index));
                }
                result.add(row);
            }
            return result;
        } catch (SQLException exception) {
            throw new IOException("The playlist database could not be read.", exception);
        } finally {
            lock.unlock();
        }
    }

    /** Runs one non-SELECT statement under the lock; inside a transaction it is committed with it, otherwise SQLite auto-commits it immediately. */
    @Override public int update(String sql, String... arguments) throws IOException {
        lock.lock();
        try (PreparedStatement statement = prepare(sql, arguments)) {
            return statement.executeUpdate();
        } catch (SQLException exception) {
            throw new IOException("The playlist database could not be changed.", exception);
        } finally {
            lock.unlock();
        }
    }

    /** Joins the running transaction when one is open on this lock, otherwise starts a new one via {@link #runOutermost}. */
    @Override public <T> T inTransaction(IWork<T> work) throws IOException {
        lock.lock();
        try {
            if (transactionDepth > 0) return work.run();
            return runOutermost(work);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Turns auto-commit off, runs the work and commits; any failure (including runtime exceptions) rolls back
     * and is rethrown, with SQL errors wrapped as {@link IOException}. The finally block always resets the
     * depth counter and restores auto-commit so later standalone statements commit on their own.
     */
    private <T> T runOutermost(IWork<T> work) throws IOException {
        try {
            connection.setAutoCommit(false);
            transactionDepth = 1;
            T result = work.run();
            connection.commit();
            return result;
        } catch (SQLException failure) {
            rollbackAfter(failure);
            throw new IOException("The playlist database failed.", failure);
        } catch (IOException | RuntimeException failure) {
            rollbackAfter(failure);
            throw failure;
        } finally {
            transactionDepth = 0;
            try {
                connection.setAutoCommit(true);
            } catch (SQLException ignored) {
                // The connection is unusable anyway; close() releases it.
            }
        }
    }

    /** Rolls back the open transaction; if the rollback itself fails, that error is attached to the original failure as suppressed so the cause is not masked. */
    private void rollbackAfter(Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    /** Closes the connection, ignoring failure; not synchronized, so the host closes it only when no work is running. */
    @Override public void close() {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // Nothing further can be done with a connection that refuses to close.
        }
    }

    /** Creates a statement and binds every argument as text at 1-based positions; the caller closes it. */
    private PreparedStatement prepare(String sql, String[] arguments) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        for (int index = 0; index < arguments.length; index++) {
            statement.setString(index + 1, arguments[index]);
        }
        return statement;
    }
}
