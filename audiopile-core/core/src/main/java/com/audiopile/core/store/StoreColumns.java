package com.audiopile.core.store;

import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * Column lists and row conversion for the portable CSV store files, plus the checkpoint fields (status, local
 * path, attempts, ...) of a Track.
 *
 * <p>The header names are stored in existing libraries, so they are fixed even where they differ
 * from current vocabulary ({@code song_id}, {@code song_key}, {@code artwork_url}). Static and stateless.
 */
public final class StoreColumns {
    /** Ordered header of the playlists file. */
    public static final List<String> PLAYLISTS = List.of(
            "playlist_name", "playlist_url", "count_verified", "expected_count", "updated_at",
            "playlist_type", "last_synced_at", "local_playlist");
    /** Ordered header of the tracks file; {@code song_*} names are saved names kept for compatibility. */
    public static final List<String> TRACKS = List.of(
            "song_id", "song_title", "artist_name", "album_name", "playlist_name",
            "playlist_position", "duration", "song_url", "playlist_url", "source_profile",
            "youtube_url", "song_key", "local_path", "status", "error_code", "return_code",
            "attempt_run_id", "attempts", "published", "artwork_url", "playlist_artwork_url",
            "album_artist", "genre");

    private StoreColumns() {}

    /** Maps a playlist to its columns in {@link #PLAYLISTS} order; booleans and numbers are rendered as plain text. */
    public static Map<String, String> row(StoredPlaylist playlist) {
        return ordered(PLAYLISTS, List.of(playlist.name(), playlist.url(),
                Boolean.toString(playlist.countVerified()), Integer.toString(playlist.expectedCount()),
                Long.toString(playlist.updatedAt()), playlist.type().name(), Long.toString(playlist.lastSyncedAt()),
                playlist.localPlaylist()));
    }

    /** Maps a stored track to its columns in {@link #TRACKS} order; the playlist name is repeated on every row so the file is readable on its own, and the duration is written as mm:ss. */
    public static Map<String, String> row(StoredTrack stored, String playlistName) {
        ProviderTrack track = stored.track();
        return ordered(TRACKS, List.of(track.trackId(), track.title(), track.artist(), track.album(),
                playlistName, Integer.toString(track.position()), formatDuration(track.durationSeconds()),
                track.trackUrl(), stored.playlistUrl(), stored.sourceProfile(), stored.youtubeUrl(), stored.key(),
                stored.localPath(), stored.status(), stored.errorCode(), Integer.toString(stored.returnCode()),
                stored.attemptRunId(), Integer.toString(stored.attempts()), Boolean.toString(stored.published()),
                track.coverArtUrl(), track.playlistCoverArtUrl(), track.albumArtist(), track.genre()));
    }

    /** Parses a playlist row tolerantly: missing columns become empty text, unparsable numbers fall back (expected count -1, times 0), a blank local playlist becomes the remote name, and the type is resolved by {@code playlistType}. */
    public static StoredPlaylist playlist(Map<String, String> row) {
        return new StoredPlaylist(value(row, "playlist_url"), value(row, "playlist_name"),
                Boolean.parseBoolean(value(row, "count_verified")),
                (int) number(row, "expected_count", -1), number(row, "updated_at", 0), playlistType(row),
                number(row, "last_synced_at", 0), value(row, "local_playlist"));
    }

    /** Uses the stored provider name unless it is missing, UNKNOWN or not a known provider, in which case the type is inferred from the playlist URL. */
    private static Provider playlistType(Map<String, String> row) {
        try {
            Provider stored = Provider.valueOf(value(row, "playlist_type"));
            if (stored != Provider.UNKNOWN) return stored;
        } catch (IllegalArgumentException ignored) {
            // Legacy files have no provider column; newer unknown values remain readable.
        }
        return StoredPlaylist.inferType(value(row, "playlist_url"));
    }

    /**
     * Parses a track row, reading legacy rows as pending imports when the checkpoint columns are absent (blank
     * status means pending, return code -1). The caller supplies the key to use when the row has no
     * {@code song_key}, so repeated tracks retain distinct membership.
     */
    public static StoredTrack track(Map<String, String> row, String defaultKey) {
        ProviderTrack track = new ProviderTrack(value(row, "song_id"), value(row, "song_title"),
                value(row, "artist_name"), value(row, "album_name"),
                (int) number(row, "playlist_position", 0), duration(value(row, "duration")),
                value(row, "song_url"), value(row, "artwork_url"), value(row, "playlist_artwork_url"),
                value(row, "album_artist"), value(row, "genre"));
        String key = value(row, "song_key");
        String status = value(row, "status");
        return new StoredTrack(key.isBlank() ? defaultKey : key, value(row, "playlist_url"), track,
                value(row, "youtube_url"), value(row, "local_path"),
                status.isBlank() ? StoredTrack.PENDING : status, value(row, "error_code"),
                (int) number(row, "return_code", -1), value(row, "attempt_run_id"),
                (int) number(row, "attempts", 0), Boolean.parseBoolean(value(row, "published")),
                value(row, "source_profile"));
    }

    /** Parses {@code ss}, {@code mm:ss} or {@code h:mm:ss} into seconds; returns -1 for null, malformed or overflowing text (each part multiplies the running total by 60 with overflow checks). */
    public static long duration(String value) {
        if (value == null || !value.matches("\\d+(?::\\d+){0,2}")) {
            return -1;
        }
        try {
            long total = 0;
            for (String part : value.split(":")) {
                total = Math.addExact(Math.multiplyExact(total, 60), Long.parseLong(part));
            }
            return total;
        } catch (ArithmeticException exception) {
            return -1;
        }
    }

    /** Renders seconds as {@code mm:ss} (minutes may exceed 59); an unknown (negative) duration becomes an empty cell. */
    private static String formatDuration(long seconds) {
        if (seconds < 0) {
            return "";
        }
        return String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    /** Reads a numeric cell, returning {@code fallback} when it is absent, blank or not a number so one bad cell does not reject the row. */
    private static long number(Map<String, String> row, String key, long fallback) {
        try {
            return Long.parseLong(value(row, key));
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    private static String value(Map<String, String> row, String key) {
        return row.getOrDefault(key, "");
    }

    /** Pairs each column name with the value at the same index, preserving column order for CSV and SQL binding. */
    private static Map<String, String> ordered(List<String> fields, List<String> values) {
        Map<String, String> row = new LinkedHashMap<>();
        for (int index = 0; index < fields.size(); index++) {
            row.put(fields.get(index), values.get(index));
        }
        return row;
    }
}
