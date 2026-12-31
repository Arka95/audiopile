package com.audiopile.core.staging;

import com.audiopile.core.interfaces.IImportStaging;
import com.audiopile.core.interfaces.ISqlDatabase;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SQL-backed {@link IImportStaging}: the parsed playlists and their Tracks of a multi-playlist job live in the
 * {@code import-staging} database (tables {@code staged_job}, {@code staged_playlist}, {@code staged_track}),
 * keyed by job id, so a very large job does not hold every Track in memory and an interrupted job leaves rows
 * that stale-job recovery can find. The data is transient: a schema version mismatch drops and recreates the
 * tables instead of migrating them. This class owns the database it is given and closes it with itself.
 */
public final class SqlImportStaging implements IImportStaging {
    /** Saved database name (a file name for hosts that keep one file per database). */
    public static final String DATABASE_NAME = "import-staging.sqlite";

    private static final int SCHEMA_VERSION = 2;
    private static final List<String> TABLES = List.of("staged_track", "staged_playlist", "staged_job");

    private final ISqlDatabase database;

    /** Takes ownership of {@code database} and makes sure its schema is current. */
    public SqlImportStaging(ISqlDatabase database) throws IOException {
        this.database = database;
        try {
            ensureSchema();
        } catch (IOException | RuntimeException failure) {
            database.close();
            throw failure;
        }
    }

    /**
     * Creates the tables when the database is new or has another schema version, dropping any older
     * staging data first. Runs in one transaction so a half-created schema is never left behind.
     */
    private void ensureSchema() throws IOException {
        database.update("PRAGMA foreign_keys=ON");
        int version = Integer.parseInt(database.query("PRAGMA user_version").get(0).get("user_version"));
        if (version == SCHEMA_VERSION) return;
        database.inTransaction(() -> {
            for (String table : TABLES) database.update("DROP TABLE IF EXISTS " + table);
            database.update("CREATE TABLE staged_job (job_id TEXT PRIMARY KEY, started_at INTEGER NOT NULL)");
            database.update("CREATE TABLE staged_playlist (job_id TEXT NOT NULL REFERENCES staged_job(job_id), "
                    + "ordinal INTEGER NOT NULL, url TEXT NOT NULL, name TEXT NOT NULL, failure_code TEXT NOT NULL, "
                    + "parse_millis INTEGER NOT NULL, count_verified INTEGER NOT NULL, expected_count INTEGER NOT NULL, "
                    + "cover_art_url TEXT NOT NULL, track_count INTEGER NOT NULL, PRIMARY KEY (job_id, ordinal))");
            database.update("CREATE TABLE staged_track (job_id TEXT NOT NULL, playlist_ordinal INTEGER NOT NULL, "
                    + "position INTEGER NOT NULL, identity TEXT NOT NULL, track_id TEXT NOT NULL, title TEXT NOT NULL, "
                    + "artist TEXT NOT NULL, album TEXT NOT NULL, track_position INTEGER NOT NULL, "
                    + "duration_seconds INTEGER NOT NULL, track_url TEXT NOT NULL, cover_art_url TEXT NOT NULL, "
                    + "playlist_cover_art_url TEXT NOT NULL, album_artist TEXT NOT NULL, genre TEXT NOT NULL, "
                    + "PRIMARY KEY (job_id, playlist_ordinal, position), "
                    + "FOREIGN KEY (job_id, playlist_ordinal) REFERENCES staged_playlist(job_id, ordinal))");
            database.update("CREATE INDEX staged_track_identity ON staged_track(job_id, identity)");
            database.update("PRAGMA user_version=" + SCHEMA_VERSION);
            return null;
        });
    }

    /** {@inheritDoc} Registering the same job id again is a no-op. */
    @Override public void begin(String jobId, long startedAtMillis) throws IOException {
        database.update("INSERT OR IGNORE INTO staged_job (job_id, started_at) VALUES (?, ?)",
                jobId, Long.toString(startedAtMillis));
    }

    /**
     * {@inheritDoc} In one transaction: removes any rows of the same ordinal, inserts the playlist row and then
     * its Tracks, so a failure leaves nothing partial. The foreign keys reject playlists of a job never begun.
     */
    @Override public void putPlaylist(String jobId, int ordinal, ProviderPlaylist playlist, long parseMillis)
            throws IOException {
        database.inTransaction(() -> {
            deleteOrdinal(jobId, ordinal);
            database.update("INSERT INTO staged_playlist (job_id, ordinal, url, name, failure_code, parse_millis, "
                            + "count_verified, expected_count, cover_art_url, track_count) VALUES (?, ?, ?, ?, '', ?, ?, ?, ?, ?)",
                    jobId, Integer.toString(ordinal), playlist.url(), playlist.name(), Long.toString(parseMillis),
                    playlist.countVerified() ? "1" : "0", Integer.toString(playlist.expectedCount()),
                    playlist.coverArtUrl(), Integer.toString(playlist.tracks().size()));
            int position = 0;
            for (ProviderTrack track : playlist.tracks()) {
                database.update("INSERT INTO staged_track (job_id, playlist_ordinal, position, identity, track_id, "
                                + "title, artist, album, track_position, duration_seconds, track_url, cover_art_url, "
                                + "playlist_cover_art_url, album_artist, genre) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        jobId, Integer.toString(ordinal), Integer.toString(position++), track.identity(),
                        track.trackId(), track.title(), track.artist(), track.album(),
                        Integer.toString(track.position()), Long.toString(track.durationSeconds()),
                        track.trackUrl(), track.coverArtUrl(), track.playlistCoverArtUrl(),
                        track.albumArtist(), track.genre());
            }
            return null;
        });
    }

    /** {@inheritDoc} */
    @Override public void putFailure(String jobId, int ordinal, String url, long parseMillis, String failureCode)
            throws IOException {
        if (failureCode.isEmpty()) throw new IllegalArgumentException("A failure needs a failure code.");
        database.inTransaction(() -> {
            deleteOrdinal(jobId, ordinal);
            database.update("INSERT INTO staged_playlist (job_id, ordinal, url, name, failure_code, parse_millis, "
                            + "count_verified, expected_count, cover_art_url, track_count) VALUES (?, ?, ?, '', ?, ?, 0, -1, '', 0)",
                    jobId, Integer.toString(ordinal), url, failureCode, Long.toString(parseMillis));
            return null;
        });
    }

    /** {@inheritDoc} */
    @Override public List<PlaylistRow> playlists(String jobId) throws IOException {
        List<PlaylistRow> rows = new ArrayList<>();
        for (Map<String, String> row : database.query("SELECT ordinal, url, name, failure_code, parse_millis, "
                + "track_count FROM staged_playlist WHERE job_id=? ORDER BY ordinal", jobId)) {
            rows.add(new PlaylistRow(Integer.parseInt(row.get("ordinal")), row.get("url"), row.get("name"),
                    row.get("failure_code"), Long.parseLong(row.get("parse_millis")),
                    Integer.parseInt(row.get("track_count"))));
        }
        return rows;
    }

    /** {@inheritDoc} Rebuilds the playlist from its row and its Tracks ordered by their staged position. */
    @Override public ProviderPlaylist playlist(String jobId, int ordinal) throws IOException {
        List<Map<String, String>> rows = database.query("SELECT url, name, count_verified, expected_count, "
                + "cover_art_url FROM staged_playlist WHERE job_id=? AND ordinal=? AND failure_code=''",
                jobId, Integer.toString(ordinal));
        if (rows.isEmpty()) return null;
        Map<String, String> row = rows.get(0);
        List<ProviderTrack> tracks = new ArrayList<>();
        for (Map<String, String> track : database.query("SELECT track_id, title, artist, album, track_position, "
                + "duration_seconds, track_url, cover_art_url, playlist_cover_art_url, album_artist, genre FROM staged_track "
                + "WHERE job_id=? AND playlist_ordinal=? ORDER BY position", jobId, Integer.toString(ordinal))) {
            tracks.add(new ProviderTrack(track.get("track_id"), track.get("title"), track.get("artist"),
                    track.get("album"), Integer.parseInt(track.get("track_position")),
                    Long.parseLong(track.get("duration_seconds")), track.get("track_url"),
                    track.get("cover_art_url"), track.get("playlist_cover_art_url"),
                    track.get("album_artist"), track.get("genre")));
        }
        return new ProviderPlaylist(new PlaylistLink(row.get("url")), row.get("name"), tracks,
                "1".equals(row.get("count_verified")), Integer.parseInt(row.get("expected_count")),
                row.get("cover_art_url"));
    }

    /**
     * {@inheritDoc} One query selects the next {@code limit} distinct identities after the cursor (keyset paging
     * on the indexed identity column) and joins every playlist containing them; the rows are grouped in Java.
     * The limit is an integer that is embedded in the statement because all bound values are text.
     */
    @Override public List<StagedIdentity> identities(String jobId, String afterIdentity, int limit)
            throws IOException {
        if (limit < 1) throw new IllegalArgumentException("The page size must be at least 1.");
        Map<String, Set<String>> urlsByIdentity = new LinkedHashMap<>();
        for (Map<String, String> row : database.query(
                "SELECT t.identity AS identity, p.url AS url FROM staged_track t "
                        + "JOIN staged_playlist p ON p.job_id=t.job_id AND p.ordinal=t.playlist_ordinal "
                        + "WHERE t.job_id=? AND t.identity IN (SELECT DISTINCT identity FROM staged_track "
                        + "WHERE job_id=? AND identity > ? ORDER BY identity LIMIT " + limit + ") "
                        + "ORDER BY t.identity, p.ordinal", jobId, jobId, afterIdentity)) {
            urlsByIdentity.computeIfAbsent(row.get("identity"), ignored -> new LinkedHashSet<>()).add(row.get("url"));
        }
        List<StagedIdentity> page = new ArrayList<>();
        urlsByIdentity.forEach((identity, urls) -> page.add(new StagedIdentity(identity, new ArrayList<>(urls))));
        return page;
    }

    /** {@inheritDoc} */
    @Override public void deleteJob(String jobId) throws IOException {
        database.inTransaction(() -> {
            database.update("DELETE FROM staged_track WHERE job_id=?", jobId);
            database.update("DELETE FROM staged_playlist WHERE job_id=?", jobId);
            database.update("DELETE FROM staged_job WHERE job_id=?", jobId);
            return null;
        });
    }

    /** {@inheritDoc} Deletes each stale job through {@link #deleteJob} after listing their ids. */
    @Override public List<String> deleteJobsStartedBefore(long cutoffMillis) throws IOException {
        List<String> stale = new ArrayList<>();
        for (Map<String, String> row : database.query("SELECT job_id FROM staged_job WHERE started_at < ?",
                Long.toString(cutoffMillis))) {
            stale.add(row.get("job_id"));
        }
        for (String jobId : stale) deleteJob(jobId);
        return stale;
    }

    /** Closes the owned database. */
    @Override public void close() {
        database.close();
    }

    /** Removes the staged Tracks and the playlist row of one ordinal inside the caller's transaction. */
    private void deleteOrdinal(String jobId, int ordinal) throws IOException {
        database.update("DELETE FROM staged_track WHERE job_id=? AND playlist_ordinal=?", jobId, Integer.toString(ordinal));
        database.update("DELETE FROM staged_playlist WHERE job_id=? AND ordinal=?", jobId, Integer.toString(ordinal));
    }
}
