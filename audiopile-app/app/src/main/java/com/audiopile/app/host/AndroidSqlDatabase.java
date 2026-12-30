package com.audiopile.app.host;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteStatement;

import com.audiopile.core.interfaces.ISqlDatabase;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Android implementation of {@link ISqlDatabase} over one {@link SQLiteDatabase}.
 *
 * <p>Responsible for running parameterised statements with text arguments and text results, translating
 * {@link SQLiteException} (and use of a closed database) into {@link IOException}, and providing nestable
 * transactions. One re-entrant lock makes threads take turns, so a transaction stays on the thread that opened it
 * (the platform ties a transaction to its thread); a depth counter makes inner {@code inTransaction} calls join the
 * outermost one, which alone commits or rolls back. Blocking disk I/O: call from worker threads only.
 */
public final class AndroidSqlDatabase implements ISqlDatabase {
    private final SQLiteDatabase database;
    private final ReentrantLock lock = new ReentrantLock();
    private int transactionDepth;

    /** Takes ownership of an open database; {@link #close()} closes it. */
    public AndroidSqlDatabase(SQLiteDatabase database) {
        this.database = database;
    }

    /** Runs the SELECT under the lock and copies every row into a column-name to text map (SQL NULL becomes {@code null}) before the cursor closes. */
    @Override public List<Map<String, String>> query(String sql, String... arguments) throws IOException {
        lock.lock();
        try (Cursor cursor = database.rawQuery(sql, arguments)) {
            String[] columns = cursor.getColumnNames();
            List<Map<String, String>> rows = new ArrayList<>();
            while (cursor.moveToNext()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int index = 0; index < columns.length; index++) {
                    row.put(columns[index], cursor.getString(index));
                }
                rows.add(row);
            }
            return rows;
        } catch (SQLiteException | IllegalStateException failure) {
            throw new IOException("The playlist database could not be read.", failure);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Runs one non-SELECT statement under the lock with every argument bound as text; inside a transaction it commits
     * with it, otherwise SQLite commits it at once. The count is the platform's changed-row count, meaningful for
     * INSERT, UPDATE and DELETE. A {@code PRAGMA} setting goes through {@code execSQL}, which the platform supports
     * for pragmas, and reports 0 rows.
     */
    @Override public int update(String sql, String... arguments) throws IOException {
        lock.lock();
        if (sql.trim().regionMatches(true, 0, "PRAGMA", 0, 6)) {
            try {
                database.execSQL(sql);
                return 0;
            } catch (SQLiteException | IllegalStateException failure) {
                throw new IOException("The playlist database could not be changed.", failure);
            } finally {
                lock.unlock();
            }
        }
        try (SQLiteStatement statement = database.compileStatement(sql)) {
            statement.bindAllArgsAsStrings(arguments);
            return statement.executeUpdateDelete();
        } catch (SQLiteException | IllegalStateException failure) {
            throw new IOException("The playlist database could not be changed.", failure);
        } finally {
            lock.unlock();
        }
    }

    /** Joins the transaction already open on this thread, otherwise starts a new one through {@link #runOutermost}. */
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
     * Begins a transaction, runs the work and marks it successful; any failure of the work (including runtime
     * exceptions) ends the transaction without the success mark, which rolls it back, and is rethrown unchanged.
     * Only a failure of begin or commit itself becomes an {@link IOException}. The depth is reset before ending so
     * later standalone statements commit on their own.
     */
    private <T> T runOutermost(IWork<T> work) throws IOException {
        try {
            database.beginTransaction();
        } catch (SQLiteException | IllegalStateException failure) {
            throw new IOException("The playlist database failed.", failure);
        }
        T result;
        try {
            transactionDepth = 1;
            result = work.run();
            database.setTransactionSuccessful();
        } catch (IOException | RuntimeException failure) {
            transactionDepth = 0;
            rollbackAfter(failure);
            throw failure;
        }
        transactionDepth = 0;
        try {
            database.endTransaction();
        } catch (SQLiteException | IllegalStateException failure) {
            throw new IOException("The playlist database failed.", failure);
        }
        return result;
    }

    /** Ends the unsuccessful transaction (a rollback); if that fails, the error is attached to the original failure as suppressed so the cause is not masked. */
    private void rollbackAfter(Exception failure) {
        try {
            database.endTransaction();
        } catch (SQLiteException | IllegalStateException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    /** Closes the database, ignoring failure; it does not take the lock, so the owner closes it only when no work is running. */
    @Override public void close() {
        try {
            database.close();
        } catch (RuntimeException ignored) {
            // Nothing further can be done with a database that refuses to close.
        }
    }
}
