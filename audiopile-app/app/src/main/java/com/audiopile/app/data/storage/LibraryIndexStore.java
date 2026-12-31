package com.audiopile.app.data.storage;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.audiopile.app.data.model.LibraryTrack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Persistent, provider-independent snapshot of the configured local music library. */
final class LibraryIndexStore implements AutoCloseable {
    static final int TAGS_VERSION = 1;
    record Entry(LibraryTrack track, long size, long modified, int tagsVersion) {
        Entry(LibraryTrack track, long size, long modified) {
            this(track, size, modified, TAGS_VERSION);
        }
    }

    private final SQLiteOpenHelper helper;

    LibraryIndexStore(Context context) {
        this(new Helper(context.getApplicationContext()));
    }

    LibraryIndexStore(SQLiteOpenHelper helper) { this.helper = helper; }

    @Override public synchronized void close() { helper.close(); }

    synchronized Map<String, Entry> entries(String root) throws StorageException {
        Map<String, Entry> result = new HashMap<>();
        try {
            try (Cursor cursor = helper.getReadableDatabase().query("library_songs",
                    new String[]{"path", "display_name", "library_path", "title", "artist", "size", "modified",
                            "album", "album_artist", "genre", "tags_version"},
                    "root=?", new String[]{root}, null, null, null)) {
                while (cursor.moveToNext()) {
                    String path = cursor.getString(0);
                    result.put(path, new Entry(new LibraryTrack(path, cursor.getString(1),
                            cursor.getString(2), cursor.getString(3), cursor.getString(4),
                            cursor.getString(7), cursor.getString(8), cursor.getString(9),
                            cursor.getLong(5), cursor.getLong(6)), cursor.getLong(5), cursor.getLong(6),
                            cursor.getInt(10)));
                }
            }
        } catch (SQLiteException exception) {
            throw new StorageException("Unable to read the local music index.", exception);
        }
        return result;
    }

    synchronized List<LibraryTrack> tracks(String root) throws StorageException {
        List<LibraryTrack> result = new ArrayList<>();
        for (Entry entry : entries(root).values()) result.add(entry.track());
        result.sort((left, right) -> String.CASE_INSENSITIVE_ORDER.compare(
                left.getLibraryPath(), right.getLibraryPath()));
        return result;
    }

    /** Apply only changed rows, then prune removed paths in the same transaction. */
    synchronized long reconcile(String root, Map<String, Entry> previous, Map<String, Entry> current)
            throws StorageException {
        try {
            SQLiteDatabase database = helper.getWritableDatabase();
            database.beginTransaction();
            try {
                database.delete("library_songs", "root<>?", new String[]{root});
                boolean changed = false;
                for (Map.Entry<String, Entry> item : current.entrySet()) {
                    Entry before = previous.get(item.getKey());
                    Entry after = item.getValue();
                    if (before != null && same(before, after)) continue;
                    changed = true;
                    ContentValues values = new ContentValues();
                    values.put("root", root);
                    values.put("path", item.getKey());
                    values.put("display_name", after.track().getDisplayName());
                    values.put("library_path", after.track().getLibraryPath());
                    values.put("title", after.track().getTitle());
                    values.put("artist", after.track().getArtist());
                    values.put("album", after.track().getAlbum());
                    values.put("album_artist", after.track().getAlbumArtist());
                    values.put("genre", after.track().getGenre());
                    values.put("tags_version", after.tagsVersion());
                    values.put("size", after.size());
                    values.put("modified", after.modified());
                    database.insertWithOnConflict("library_songs", null, values, SQLiteDatabase.CONFLICT_REPLACE);
                }
                for (String oldPath : previous.keySet()) {
                    if (!current.containsKey(oldPath)) {
                        database.delete("library_songs", "root=? AND path=?", new String[]{root, oldPath});
                        changed = true;
                    }
                }
                if (changed) {
                    database.execSQL("INSERT OR IGNORE INTO library_index_state(root,generation) VALUES(?,0)",
                            new Object[]{root});
                    database.execSQL("UPDATE library_index_state SET generation=generation+1 WHERE root=?",
                            new Object[]{root});
                }
                database.setTransactionSuccessful();
                return generation(database, root);
            } finally {
                database.endTransaction();
            }
        } catch (SQLiteException exception) {
            throw new StorageException("Unable to update the local music index.", exception);
        }
    }

    /** Drop one deleted track so cached snapshots never show it before the next rescan. */
    synchronized void remove(String root, String path) throws StorageException {
        try {
            SQLiteDatabase database = helper.getWritableDatabase();
            database.beginTransaction();
            try {
                if (database.delete("library_songs", "root=? AND path=?", new String[]{root, path}) > 0) {
                    database.execSQL("INSERT OR IGNORE INTO library_index_state(root,generation) VALUES(?,0)",
                            new Object[]{root});
                    database.execSQL("UPDATE library_index_state SET generation=generation+1 WHERE root=?",
                            new Object[]{root});
                }
                database.setTransactionSuccessful();
            } finally {
                database.endTransaction();
            }
        } catch (SQLiteException exception) {
            throw new StorageException("Unable to update the local music index.", exception);
        }
    }

    /** Returns the cover art version of one indexed song from its stored size and modified time, or "" when it is not indexed. */
    synchronized String coverArtVersion(String root, String path) throws StorageException {
        try (Cursor cursor = helper.getReadableDatabase().query("library_songs", new String[]{"size", "modified"},
                "root=? AND path=?", new String[]{root, path}, null, null, null)) {
            return cursor.moveToFirst() ? LibraryTrack.coverArtVersion(cursor.getLong(0), cursor.getLong(1)) : "";
        } catch (SQLiteException exception) {
            throw new StorageException("Unable to read the local music index.", exception);
        }
    }

    synchronized long generation(String root) throws StorageException {
        try {
            return generation(helper.getReadableDatabase(), root);
        } catch (SQLiteException exception) {
            throw new StorageException("Unable to read the local music index version.", exception);
        }
    }

    private static long generation(SQLiteDatabase database, String root) {
        try (Cursor cursor = database.query("library_index_state", new String[]{"generation"},
                "root=?", new String[]{root}, null, null, null)) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }

    private static boolean same(Entry left, Entry right) {
        return left.size() == right.size() && left.modified() == right.modified()
                && left.track().getDisplayName().equals(right.track().getDisplayName())
                && left.track().getLibraryPath().equals(right.track().getLibraryPath())
                && left.track().getTitle().equals(right.track().getTitle())
                && left.track().getArtist().equals(right.track().getArtist())
                && left.track().getAlbum().equals(right.track().getAlbum())
                && left.track().getAlbumArtist().equals(right.track().getAlbumArtist())
                && left.track().getGenre().equals(right.track().getGenre())
                && left.tagsVersion() == right.tagsVersion();
    }

    static final class Helper extends SQLiteOpenHelper {
        Helper(Context context) {
            super(context, "library_index.db", null, 2);
        }

        @Override public void onCreate(SQLiteDatabase database) {
            database.execSQL("CREATE TABLE library_songs (root TEXT NOT NULL, path TEXT NOT NULL, " +
                    "display_name TEXT NOT NULL, library_path TEXT NOT NULL, title TEXT NOT NULL, " +
                    "artist TEXT NOT NULL, size INTEGER NOT NULL, modified INTEGER NOT NULL, " +
                    "album TEXT NOT NULL DEFAULT '', album_artist TEXT NOT NULL DEFAULT '', " +
                    "genre TEXT NOT NULL DEFAULT '', tags_version INTEGER NOT NULL DEFAULT 0, " +
                    "PRIMARY KEY(root,path))");
            database.execSQL("CREATE TABLE library_index_state (root TEXT PRIMARY KEY NOT NULL, " +
                    "generation INTEGER NOT NULL)");
        }

        @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                for (String column : List.of("album", "album_artist", "genre")) {
                    database.execSQL("ALTER TABLE library_songs ADD COLUMN " + column + " TEXT NOT NULL DEFAULT ''");
                }
                database.execSQL("ALTER TABLE library_songs ADD COLUMN tags_version INTEGER NOT NULL DEFAULT 0");
            }
        }
    }
}
