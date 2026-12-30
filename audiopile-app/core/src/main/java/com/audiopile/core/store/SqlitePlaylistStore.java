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
/** SQLite store with exactly two application tables: playlists and attributed tracks.
 * The table is still named {@code songs} because existing databases use that name.
 */
public final class SqlitePlaylistStore implements IPlaylistStore {
    static final int SCHEMA_VERSION = 4;
    private static final String PLAYLISTS = "playlists";
    private static final String TRACKS = "songs";

    private final ISqlDatabase database;

    public SqlitePlaylistStore(ISqlDatabase database) throws IOException {
        this.database = database;
        database.update("PRAGMA foreign_keys=ON");
        migrateSchema();
    }

    @Override public synchronized List<StoredPlaylist> playlists() throws IOException {
        List<StoredPlaylist> result = new ArrayList<>();
        for (Map<String, String> row : database.query("SELECT * FROM " + PLAYLISTS + " ORDER BY rowid")) {
            result.add(StoreColumns.playlist(row));
        }
        return result;
    }

    @Override public synchronized StoredPlaylist playlist(String url) throws IOException {
        List<Map<String, String>> found = database.query(
                "SELECT * FROM " + PLAYLISTS + " WHERE playlist_url=?", url);
        return found.isEmpty() ? null : StoreColumns.playlist(found.get(0));
    }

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

    @Override public synchronized List<StoredTrack> tracks(String playlistUrl) throws IOException {
        List<StoredTrack> result = new ArrayList<>();
        for (Map<String, String> row : database.query("SELECT * FROM " + TRACKS
                + " WHERE playlist_url=? ORDER BY CAST(playlist_position AS INTEGER),rowid", playlistUrl)) {
            result.add(StoreColumns.track(row, ""));
        }
        return result;
    }

    /** Delete one store source and its track occurrences in one database transaction.
     * Local playlist documents and audio files are outside this operation.
     */
    @Override public synchronized void deletePlaylist(String url) throws IOException {
        database.inTransaction(() -> {
            database.update("DELETE FROM " + TRACKS + " WHERE playlist_url=?", url);
            database.update("DELETE FROM " + PLAYLISTS + " WHERE playlist_url=?", url);
            return null;
        });
    }

    /** Replace provider metadata and membership in a single transaction without touching audio.
     * Existing download checkpoints are supplied by the metadata reconciliation action.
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

    @Override public synchronized Map<String, Integer> trackCounts() throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, String> row : database.query(
                "SELECT playlist_url, COUNT(*) AS total FROM " + TRACKS + " GROUP BY playlist_url")) {
            counts.put(row.get("playlist_url"), Integer.parseInt(row.get("total")));
        }
        return counts;
    }

    @Override public synchronized void putTrack(StoredTrack stored) throws IOException {
        StoredPlaylist playlist = playlist(stored.playlistUrl());
        if (playlist == null) {
            throw new IOException("The track has no playlist store entry.");
        }
        Map<String, String> row = new LinkedHashMap<>(StoreColumns.row(stored, playlist.name()));
        row.put("identity", stored.track().identity());
        insert("INSERT OR REPLACE", TRACKS, row);
    }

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

    @Override public synchronized void deleteTrack(String key) throws IOException {
        database.update("DELETE FROM " + TRACKS + " WHERE song_key=?", key);
    }

    /** Commit a parsed CSV union and blacklist pruning in one SQLite transaction.
     * Invalid input is rejected before this boundary; failures leave existing checkpoints intact.
     */
    public synchronized void mergeFrom(IPlaylistStore source, TrackBlacklist blacklist) throws IOException {
        database.inTransaction(() -> {
            StoreMerge.merge(this, source, blacklist);
            return null;
        });
    }

    /** Bootstrap both relations transactionally so interrupted imports leave no partial store.
     * Existing track identities and per-occurrence membership remain unchanged.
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

    public synchronized void replaceFrom(IPlaylistStore source) throws IOException {
        database.inTransaction(() -> {
            database.update("DELETE FROM " + TRACKS);
            database.update("DELETE FROM " + PLAYLISTS);
            importFrom(source);
            return null;
        });
    }

    @Override public void close() {
        database.close();
    }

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

    private void createSchema() throws IOException {
        database.update(table(PLAYLISTS, StoreColumns.PLAYLISTS, "playlist_url", ""));
        database.update(table(TRACKS, StoreColumns.TRACKS, "song_key",
                ", identity TEXT NOT NULL, FOREIGN KEY(playlist_url) REFERENCES playlists(playlist_url)"));
        database.update("CREATE INDEX songs_identity ON songs(identity,status)");
        database.update("CREATE INDEX songs_playlist ON songs(playlist_url)");
    }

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

    private static String table(String name, List<String> fields, String primary, String extra) {
        List<String> declarations = new ArrayList<>();
        for (String field : fields) {
            declarations.add(field + " TEXT NOT NULL" + (field.equals(primary) ? " PRIMARY KEY" : ""));
        }
        return "CREATE TABLE " + name + " (" + String.join(",", declarations) + extra + ")";
    }
}
