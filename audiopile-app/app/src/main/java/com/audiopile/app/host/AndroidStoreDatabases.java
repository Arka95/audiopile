package com.audiopile.app.host;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import com.audiopile.core.interfaces.ISqlDatabase;
import com.audiopile.core.interfaces.IStoreDatabases;

import java.io.IOException;

/**
 * Android implementation of {@link IStoreDatabases}: opens the playlist store's SQLite files in the app's private
 * {@code databases} folder.
 *
 * <p>Responsible only for opening. Core chooses the file name ({@code catalog-<hash>.sqlite}, the same name the app
 * has always used for the same library tree) and owns the schema and its {@code user_version}, which match the
 * layout created by the app's earlier {@code SQLiteOpenHelper}, so existing databases open unchanged. Foreign keys are
 * enabled on open, as that helper did. Each call returns a new independent database that the caller closes.
 */
public final class AndroidStoreDatabases implements IStoreDatabases {
    private final Context context;

    /** Keeps the application context used to locate the private database folder; nothing is opened yet. */
    public AndroidStoreDatabases(Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * Opens (creating an empty file if missing) the named database in the app's database folder and turns on foreign
     * keys. A name with path separators or any SQLite failure becomes an {@link IOException}; the half-opened
     * database is closed in that case.
     */
    @Override public ISqlDatabase open(String name) throws IOException {
        SQLiteDatabase database = null;
        try {
            database = context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null);
            database.setForeignKeyConstraintsEnabled(true);
            return new AndroidSqlDatabase(database);
        } catch (SQLiteException | IllegalArgumentException | IllegalStateException failure) {
            if (database != null) database.close();
            throw new IOException("The playlist database could not be opened.", failure);
        }
    }
}
