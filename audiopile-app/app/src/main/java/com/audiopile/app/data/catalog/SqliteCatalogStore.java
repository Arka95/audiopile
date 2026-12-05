package com.audiopile.app.data.catalog;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;

import com.audiopile.app.importing.RemoteTrack;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** SQLite catalog with exactly two application tables: playlists and attributed songs. */
public final class SqliteCatalogStore implements CatalogStore {
    private final Helper helper;

    public SqliteCatalogStore(Context context, String databaseName) {
        helper = new Helper(context.getApplicationContext(), databaseName);
    }

    @Override public synchronized List<CatalogPlaylist> playlists() throws IOException {
        List<CatalogPlaylist> result = new ArrayList<>();
        for (Map<String, String> row : rows("playlists", null, null, "rowid")) {
            result.add(CatalogColumns.playlist(row));
        }
        return result;
    }

    @Override public synchronized CatalogPlaylist playlist(String url) throws IOException {
        List<Map<String, String>> found = rows("playlists", "playlist_url=?", new String[]{url}, null);
        return found.isEmpty() ? null : CatalogColumns.playlist(found.get(0));
    }

    @Override public synchronized void putPlaylist(CatalogPlaylist playlist) throws IOException {
        try {
            SQLiteDatabase database = helper.getWritableDatabase();
            ContentValues values = values(CatalogColumns.row(playlist));
            if (database.update("playlists", values, "playlist_url=?", new String[]{playlist.url()}) == 0) {
                database.insertOrThrow("playlists", null, values);
            }
        } catch (SQLiteException exception) {
            throw new IOException("Unable to persist the playlist catalog.", exception);
        }
    }

    @Override public synchronized List<CatalogSong> songs(String playlistUrl) throws IOException {
        List<CatalogSong> result = new ArrayList<>();
        for (Map<String, String> row : rows(
                "songs", "playlist_url=?", new String[]{playlistUrl}, "CAST(playlist_position AS INTEGER),rowid")) {
            result.add(CatalogColumns.song(row, ""));
        }
        return result;
    }

    /** Delete one catalog source and its song occurrences in one database transaction.
     * Local playlist documents and audio files are outside this operation.
     */
    @Override public synchronized void deletePlaylist(String url) throws IOException {
        try {
            SQLiteDatabase database = helper.getWritableDatabase();
            database.beginTransaction();
            try {
                database.delete("songs", "playlist_url=?", new String[]{url});
                database.delete("playlists", "playlist_url=?", new String[]{url});
                database.setTransactionSuccessful();
            } finally {
                database.endTransaction();
            }
        } catch (SQLiteException exception) {
            throw new IOException("Unable to delete the playlist catalog entry.", exception);
        }
    }

    /** Replace provider metadata and membership in a single transaction without touching audio.
     * Existing download checkpoints are supplied by the metadata reconciliation action.
     */
    @Override public synchronized void replacePlaylist(CatalogPlaylist playlist, List<CatalogSong> songs)
            throws IOException {
        SQLiteDatabase database = helper.getWritableDatabase();
        database.beginTransaction();
        try {
            for (CatalogSong song : songs) {
                if (!playlist.url().equals(song.playlistUrl())) throw new IOException("Wrong playlist attribution.");
            }
            database.delete("songs", "playlist_url=?", new String[] {playlist.url()});
            putPlaylist(playlist);
            for (CatalogSong song : songs) putSong(song);
            database.setTransactionSuccessful();
        } catch (SQLiteException exception) {
            throw new IOException("Unable to refresh the playlist catalog.", exception);
        } finally {
            database.endTransaction();
        }
    }

    @Override public synchronized Map<String, Integer> songCounts() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        try (Cursor cursor = helper.getReadableDatabase().rawQuery(
                "SELECT playlist_url, COUNT(*) FROM songs GROUP BY playlist_url", null)) {
            while (cursor.moveToNext()) counts.put(cursor.getString(0), cursor.getInt(1));
            return counts;
        } catch (SQLiteException exception) {
            throw new IOException("Unable to count catalog songs.", exception);
        }
    }

    @Override public synchronized void putSong(CatalogSong song) throws IOException {
        try {
            CatalogPlaylist playlist = playlist(song.playlistUrl());
            if (playlist == null) {
                throw new IOException("The song has no playlist catalog entry.");
            }
            ContentValues values = values(CatalogColumns.row(song, playlist.name()));
            values.put("identity", song.track().identity());
            if (helper.getWritableDatabase().insertWithOnConflict(
                    "songs", null, values, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
                throw new IOException("The song checkpoint was not saved.");
            }
        } catch (SQLiteException exception) {
            throw new IOException("Unable to checkpoint the song.", exception);
        }
    }

    @Override public synchronized CatalogSong downloaded(RemoteTrack track) throws IOException {
        if (track.songId().isBlank()) {
            for (Map<String, String> row : rows("songs", "status=? AND local_path<>''",
                    new String[]{CatalogSong.DOWNLOADED}, "rowid")) {
                CatalogSong song = CatalogColumns.song(row, "");
                if (song.track().matches(track)) return song;
            }
            return null;
        }
        List<Map<String, String>> found = rows("songs",
                "identity=? AND status=? AND local_path<>''",
                new String[]{track.identity(), CatalogSong.DOWNLOADED}, "rowid");
        return found.isEmpty() ? null : CatalogColumns.song(found.get(0), "");
    }

    @Override public synchronized void deleteSong(String key) throws IOException {
        try {
            helper.getWritableDatabase().delete("songs", "song_key=?", new String[]{key});
        } catch (SQLiteException exception) {
            throw new IOException("Unable to delete the song catalog entry.", exception);
        }
    }

    /** Commit a parsed CSV union and blacklist pruning in one SQLite transaction.
     * Invalid input is rejected before this boundary; failures leave existing checkpoints intact.
     */
    public synchronized void mergeFrom(CatalogStore source, SongBlacklist blacklist) throws IOException {
        SQLiteDatabase database = helper.getWritableDatabase();
        database.beginTransaction();
        try {
            CatalogMerge.merge(this, source, blacklist);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    private List<Map<String, String>> rows(
            String table, String selection, String[] arguments, String order) throws IOException {
        try (Cursor cursor = helper.getReadableDatabase().query(
                table, null, selection, arguments, null, null, order)) {
            List<Map<String, String>> result = new ArrayList<>();
            while (cursor.moveToNext()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (String column : cursor.getColumnNames()) {
                    row.put(column, cursor.getString(cursor.getColumnIndexOrThrow(column)));
                }
                result.add(row);
            }
            return result;
        } catch (SQLiteException exception) {
            throw new IOException("Unable to read catalog storage.", exception);
        }
    }

    private static ContentValues values(Map<String, String> row) {
        ContentValues values = new ContentValues();
        for (Map.Entry<String, String> entry : row.entrySet()) {
            values.put(entry.getKey(), entry.getValue());
        }
        return values;
    }

    /** Bootstrap both relations transactionally so interrupted imports leave no partial catalog.
     * Existing song identities and per-occurrence membership remain unchanged.
     */
    public void importFrom(CatalogStore source) throws IOException {
        SQLiteDatabase database = helper.getWritableDatabase();
        database.beginTransaction();
        try {
            for (CatalogPlaylist playlist : source.playlists()) {
                putPlaylist(playlist);
                for (CatalogSong song : source.songs(playlist.url())) {
                    putSong(song);
                }
            }
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    public void replaceFrom(CatalogStore source) throws IOException {
        SQLiteDatabase database = helper.getWritableDatabase();
        database.beginTransaction();
        try {
            database.delete("songs", null, null);
            database.delete("playlists", null, null);
            importFrom(source);
            database.setTransactionSuccessful();
        } finally {
            database.endTransaction();
        }
    }

    @Override public void close() {
        helper.close();
    }

    private static final class Helper extends SQLiteOpenHelper {
        private Helper(Context context, String name) {
            super(context, name, null, 4);
        }

        @Override public void onConfigure(SQLiteDatabase database) {
            database.setForeignKeyConstraintsEnabled(true);
        }

        @Override public void onCreate(SQLiteDatabase database) {
            database.execSQL(schema("playlists", CatalogColumns.PLAYLISTS, "playlist_url", ""));
            database.execSQL(schema("songs", CatalogColumns.SONGS, "song_key",
                    ", identity TEXT NOT NULL, FOREIGN KEY(playlist_url) REFERENCES playlists(playlist_url)"));
            database.execSQL("CREATE INDEX songs_identity ON songs(identity,status)");
            database.execSQL("CREATE INDEX songs_playlist ON songs(playlist_url)");
        }

        @Override public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
            if (oldVersion < 2) {
                database.execSQL("ALTER TABLE playlists ADD COLUMN playlist_type TEXT NOT NULL DEFAULT ''");
                try (Cursor cursor = database.query("playlists", new String[]{"playlist_url"},
                        null, null, null, null, null)) {
                    while (cursor.moveToNext()) {
                        String url = cursor.getString(0);
                        ContentValues values = new ContentValues();
                        values.put("playlist_type", CatalogPlaylist.inferType(url).name());
                        database.update("playlists", values, "playlist_url=?", new String[]{url});
                    }
                }
            }
            if (oldVersion < 3) {
                database.execSQL("ALTER TABLE songs ADD COLUMN artwork_url TEXT NOT NULL DEFAULT ''");
                database.execSQL("ALTER TABLE songs ADD COLUMN playlist_artwork_url TEXT NOT NULL DEFAULT ''");
            }
            if (oldVersion < 4) {
                database.execSQL("ALTER TABLE playlists ADD COLUMN last_synced_at TEXT NOT NULL DEFAULT '0'");
            }
        }

        private static String schema(String table, List<String> fields, String primary, String extra) {
            List<String> declarations = new ArrayList<>();
            for (String field : fields) {
                declarations.add(field + " TEXT NOT NULL" + (field.equals(primary) ? " PRIMARY KEY" : ""));
            }
            return "CREATE TABLE " + table + " (" + String.join(",", declarations) + extra + ")";
        }
    }
}
