package com.audiopile.core.store;

import com.audiopile.core.interfaces.ISqlDatabase;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * SQLite implementation of {@link IPlaylistStore} with exactly two application tables: playlists and attributed tracks.
 *
 * <p>The tracks table is still named {@code songs} (and uses {@code song_key}, {@code artwork_url} columns)
 * because existing databases use those saved names. Responsible for schema creation and versioned upgrades
 * (keyed on SQLite's {@code user_version}), mapping rows through {@link StoreColumns}, and making multi-row
 * operations atomic with transactions. Every public method is synchronized so one store instance is safe
 * across import threads; the underlying {@link ISqlDatabase} may block on I/O.
 */
public final class SqlitePlaylistStore implements IPlaylistStore {
    static final int SCHEMA_VERSION = 4;
    private static final String PLAYLISTS = "playlists";
    private static final String TRACKS = "songs";

    private final ISqlDatabase database;

    /** Takes ownership of the open database (closed by {@link #close()}), enables foreign keys for this connection, then creates or upgrades the schema. */
    public SqlitePlaylistStore(ISqlDatabase database) throws IOException {
        this.database = database;
        database.update("PRAGMA foreign_keys=ON");
        migrateSchema();
    }

    /** Returns every playlist in insertion order ({@code rowid}), which keeps list order stable across restarts. */
    @Override public synchronized List<StoredPlaylist> playlists() throws IOException {
        List<StoredPlaylist> result = new ArrayList<>();
        for (Map<String, String> row : database.query("SELECT * FROM " + PLAYLISTS + " ORDER BY rowid")) {
            result.add(StoreColumns.playlist(row));
        }
        return result;
    }

    /** Looks up one playlist by its source URL (the primary key); returns {@code null} when absent. */
    @Override public synchronized StoredPlaylist playlist(String url) throws IOException {
        List<Map<String, String>> found = database.query(
                "SELECT * FROM " + PLAYLISTS + " WHERE playlist_url=?", url);
        return found.isEmpty() ? null : StoreColumns.playlist(found.get(0));
    }

    /**
     * Upserts the playlist by URL: UPDATE first, INSERT only when no row changed. This avoids INSERT OR REPLACE,
     * which would delete and re-create the row that the tracks' foreign key points to.
     */
    @Override public synchronized void putPlaylist(StoredPlaylist playlist) throws IOException {
        Map<String, String> row = StoreColumns.row(playlist);
        List<String> values = new ArrayList<>(row.values());
        List<String> updateValues = new ArrayList<>(values);
        updateValues.add(playlist.url());
        String assignments = String.join(",", row.keySet().stream().map(column -> column + "=?").toList());
        int changed = database.update(
                "UPDATE " + PLAYLISTS + " SET " + assignments + " WHERE playlist_url=?",
                updateValues.toArray(new String[0]));
        if (changed == 0) insert("INSERT", PLAYLISTS, row);
    }

    /** Returns the playlist's track occurrences ordered by numeric playlist position, then insertion order; position is stored as text, hence the CAST. */
    @Override public synchronized List<StoredTrack> tracks(String playlistUrl) throws IOException {
        List<StoredTrack> result = new ArrayList<>();
        for (Map<String, String> row : database.query("SELECT * FROM " + TRACKS
                + " WHERE playlist_url=? ORDER BY CAST(playlist_position AS INTEGER),rowid", playlistUrl)) {
            result.add(StoreColumns.track(row, ""));
        }
        return result;
    }

    /**
     * Deletes one store source and its track occurrences in one database transaction.
     * Tracks are removed first because of the foreign key; local playlist documents and audio files are
     * outside this operation.
     */
    @Override public synchronized void deletePlaylist(String url) throws IOException {
        database.inTransaction(() -> {
            database.update("DELETE FROM " + TRACKS + " WHERE playlist_url=?", url);
            database.update("DELETE FROM " + PLAYLISTS + " WHERE playlist_url=?", url);
            return null;
        });
    }

    /**
     * Replaces provider metadata and membership in a single transaction without touching audio.
     * Existing download checkpoints are supplied by the metadata reconciliation action. Rejects tracks
     * attributed to a different playlist before anything is written; the playlist row is kept (upserted)
     * while its tracks are deleted and re-inserted.
     */
    @Override public synchronized void replacePlaylist(StoredPlaylist playlist, List<StoredTrack> tracks)
            throws IOException {
        for (StoredTrack stored : tracks) {
            if (!playlist.url().equals(stored.playlistUrl())) throw new IOException("Wrong playlist attribution.");
        }
        database.inTransaction(() -> {
            database.update("DELETE FROM " + TRACKS + " WHERE playlist_url=?", playlist.url());
            putPlaylist(playlist);
            for (StoredTrack stored : tracks) putTrack(stored);
            return null;
        });
    }

    /**
     * Upserts one track occurrence by its key ({@code INSERT OR REPLACE} on the {@code song_key} primary key).
     * The playlist must already exist; the denormalized playlist name comes from it and the {@code identity}
     * column (used for fast download lookup) is derived from the track.
     */
    @Override public synchronized void putTrack(StoredTrack stored) throws IOException {
        StoredPlaylist playlist = playlist(stored.playlistUrl());
        if (playlist == null) {
            throw new IOException("The track has no playlist store entry.");
        }
        Map<String, String> row = new LinkedHashMap<>(StoreColumns.row(stored, playlist.name()));
        row.put("identity", stored.track().identity());
        insert("INSERT OR REPLACE", TRACKS, row);
    }

    /**
     * Finds an already downloaded occurrence (status downloaded with a local path) matching the wanted track.
     * Tracks with a provider ID use the indexed {@code identity} lookup; tracks without an ID are matched by
     * title and artist in memory over all downloaded rows, oldest first.
     */
    @Override public synchronized StoredTrack downloaded(ProviderTrack wanted) throws IOException {
        if (wanted.trackId().isBlank()) {
            for (Map<String, String> row : database.query("SELECT * FROM " + TRACKS
                    + " WHERE status=? AND local_path<>'' ORDER BY rowid", StoredTrack.DOWNLOADED)) {
                StoredTrack stored = StoreColumns.track(row, "");
                if (stored.track().matches(wanted)) return stored;
            }
            return null;
        }
        List<Map<String, String>> found = database.query("SELECT * FROM " + TRACKS
                + " WHERE identity=? AND status=? AND local_path<>'' ORDER BY rowid",
                wanted.identity(), StoredTrack.DOWNLOADED);
        return found.isEmpty() ? null : StoreColumns.track(found.get(0), "");
    }

    /** Deletes one track occurrence by its {@code song_key}; deleting a key that does not exist is not an error. */
    @Override public synchronized void deleteTrack(String key) throws IOException {
        database.update("DELETE FROM " + TRACKS + " WHERE song_key=?", key);
    }

    /**
     * Commits a parsed CSV union and blacklist pruning in one SQLite transaction.
     * Invalid input is rejected before this boundary; failures leave existing checkpoints intact. The merge
     * rules themselves live in {@link StoreMerge#merge}.
     */
    public synchronized void mergeFrom(IPlaylistStore source, TrackBlacklist blacklist) throws IOException {
        database.inTransaction(() -> {
            StoreMerge.merge(this, source, blacklist);
            return null;
        });
    }

    /**
     * Bootstraps both relations transactionally so interrupted imports leave no partial store.
     * Existing track identities and per-occurrence membership remain unchanged. Rows already present are
     * overwritten by key; rows not in the source are kept (see {@link #replaceFrom} to clear first).
     */
    public synchronized void importFrom(IPlaylistStore source) throws IOException {
        database.inTransaction(() -> {
            for (StoredPlaylist playlist : source.playlists()) {
                putPlaylist(playlist);
                for (StoredTrack stored : source.tracks(playlist.url())) {
                    putTrack(stored);
                }
            }
            return null;
        });
    }

    /** Makes this store an exact copy of the source in one transaction: deletes all tracks then playlists (foreign-key order) and re-imports, so a failure restores the old content. Used when migrating backends. */
    public synchronized void replaceFrom(IPlaylistStore source) throws IOException {
        database.inTransaction(() -> {
            database.update("DELETE FROM " + TRACKS);
            database.update("DELETE FROM " + PLAYLISTS);
            importFrom(source);
            return null;
        });
    }

    /** Closes the underlying database; the store must not be used afterwards. */
    @Override public void close() {
        database.close();
    }

    /** Builds {@code <verb> INTO table (columns) VALUES (?,...)} from the row's keys, binding the values as arguments; the verb is {@code INSERT} or {@code INSERT OR REPLACE}. Column names come from {@link StoreColumns}, never from user data. */
    private void insert(String verb, String table, Map<String, String> row) throws IOException {
        String columns = String.join(",", row.keySet());
        String placeholders = String.join(",", Collections.nCopies(row.size(), "?"));
        database.update(verb + " INTO " + table + " (" + columns + ") VALUES (" + placeholders + ")",
                row.values().toArray(new String[0]));
    }

    /** Creates the tables in a new database, or upgrades an older one, keyed on SQLite's user_version. */
    private void migrateSchema() throws IOException {
        int version = Integer.parseInt(database.query("PRAGMA user_version").get(0).get("user_version"));
        if (version == SCHEMA_VERSION) return;
        database.inTransaction(() -> {
            if (version == 0) {
                createSchema();
            } else {
                upgradeSchema(version);
            }
            database.update("PRAGMA user_version=" + SCHEMA_VERSION);
            return null;
        });
    }

    /** Creates both tables and their indexes (the {@code identity,status} index serves {@link #downloaded}, the playlist index serves {@link #tracks}) for a brand-new database. */
    private void createSchema() throws IOException {
        database.update(table(PLAYLISTS, StoreColumns.PLAYLISTS, "playlist_url", ""));
        database.update(table(TRACKS, StoreColumns.TRACKS, "song_key",
                ", identity TEXT NOT NULL, FOREIGN KEY(playlist_url) REFERENCES playlists(playlist_url)"));
        database.update("CREATE INDEX songs_identity ON songs(identity,status)");
        database.update("CREATE INDEX songs_playlist ON songs(playlist_url)");
    }

    /**
     * Applies each missing schema step in order, so any older version reaches the current one:
     * v2 added the playlist type (backfilled from the URL), v3 added cover-art URL columns
     * ({@code artwork_url} is a saved name), v4 added the last-synced timestamp. Runs inside the migration transaction.
     */
    private void upgradeSchema(int oldVersion) throws IOException {
        if (oldVersion < 2) {
            database.update("ALTER TABLE playlists ADD COLUMN playlist_type TEXT NOT NULL DEFAULT ''");
            for (Map<String, String> row : database.query("SELECT playlist_url FROM playlists")) {
                String url = row.get("playlist_url");
                database.update("UPDATE playlists SET playlist_type=? WHERE playlist_url=?",
                        StoredPlaylist.inferType(url).name(), url);
            }
        }
        if (oldVersion < 3) {
            database.update("ALTER TABLE songs ADD COLUMN artwork_url TEXT NOT NULL DEFAULT ''");
            database.update("ALTER TABLE songs ADD COLUMN playlist_artwork_url TEXT NOT NULL DEFAULT ''");
        }
        if (oldVersion < 4) {
            database.update("ALTER TABLE playlists ADD COLUMN last_synced_at TEXT NOT NULL DEFAULT '0'");
        }
    }

    /** Builds a {@code CREATE TABLE} statement declaring every field as {@code TEXT NOT NULL}, marking {@code primary} as the primary key and appending extra constraints or columns verbatim. */
    private static String table(String name, List<String> fields, String primary, String extra) {
        List<String> declarations = new ArrayList<>();
        for (String field : fields) {
            declarations.add(field + " TEXT NOT NULL" + (field.equals(primary) ? " PRIMARY KEY" : ""));
        }
        return "CREATE TABLE " + name + " (" + String.join(",", declarations) + extra + ")";
    }
}
