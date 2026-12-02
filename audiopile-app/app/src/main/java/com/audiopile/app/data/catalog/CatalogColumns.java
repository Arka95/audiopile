package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.PlaylistType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Stable Python-compatible CSV columns plus Android checkpoint fields for both backends. */
public final class CatalogColumns {
    public static final List<String> PLAYLISTS = List.of(
            "playlist_name", "playlist_url", "document_uri", "count_verified", "expected_count", "updated_at",
            "playlist_type", "last_synced_at");
    public static final List<String> SONGS = List.of(
            "song_id", "song_title", "artist_name", "album_name", "playlist_name",
            "playlist_position", "duration", "song_url", "playlist_url", "source_profile",
            "youtube_url", "song_key", "local_path", "status", "error_code", "return_code",
            "attempt_run_id", "attempts", "published", "artwork_url", "playlist_artwork_url");

    private CatalogColumns() {}

    public static Map<String, String> row(CatalogPlaylist playlist) {
        return ordered(PLAYLISTS, List.of(playlist.name(), playlist.url(), playlist.documentUri(),
                Boolean.toString(playlist.countVerified()), Integer.toString(playlist.expectedCount()),
                Long.toString(playlist.updatedAt()), playlist.type().name(), Long.toString(playlist.lastSyncedAt())));
    }

    public static Map<String, String> row(CatalogSong song, String playlistName) {
        RemoteTrack track = song.track();
        return ordered(SONGS, List.of(track.songId(), track.title(), track.artist(), track.album(),
                playlistName, Integer.toString(track.position()), formatDuration(track.durationSeconds()),
                track.songUrl(), song.playlistUrl(), song.sourceProfile(), song.youtubeUrl(), song.key(),
                song.localPath(), song.status(), song.errorCode(), Integer.toString(song.returnCode()),
                song.attemptRunId(), Integer.toString(song.attempts()), Boolean.toString(song.published()),
                track.artworkUrl(), track.playlistArtworkUrl()));
    }

    public static CatalogPlaylist playlist(Map<String, String> row) {
        return new CatalogPlaylist(value(row, "playlist_url"), value(row, "playlist_name"),
                value(row, "document_uri"), Boolean.parseBoolean(value(row, "count_verified")),
                (int) number(row, "expected_count", -1), number(row, "updated_at", 0), playlistType(row),
                number(row, "last_synced_at", 0));
    }

    private static PlaylistType playlistType(Map<String, String> row) {
        try {
            PlaylistType stored = PlaylistType.valueOf(value(row, "playlist_type"));
            if (stored != PlaylistType.UNKNOWN) return stored;
        } catch (IllegalArgumentException ignored) {
            // Legacy files have no provider column; newer unknown values remain readable.
        }
        return CatalogPlaylist.inferType(value(row, "playlist_url"));
    }

    /** Read Python rows as pending imports when Android-specific columns are absent.
     * The caller supplies an occurrence key so repeated songs retain distinct membership.
     */
    public static CatalogSong song(Map<String, String> row, String defaultKey) {
        RemoteTrack track = new RemoteTrack(value(row, "song_id"), value(row, "song_title"),
                value(row, "artist_name"), value(row, "album_name"),
                (int) number(row, "playlist_position", 0), duration(value(row, "duration")),
                value(row, "song_url"), value(row, "artwork_url"), value(row, "playlist_artwork_url"));
        String key = value(row, "song_key");
        String status = value(row, "status");
        return new CatalogSong(key.isBlank() ? defaultKey : key, value(row, "playlist_url"), track,
                value(row, "youtube_url"), value(row, "local_path"),
                status.isBlank() ? CatalogSong.PENDING : status, value(row, "error_code"),
                (int) number(row, "return_code", -1), value(row, "attempt_run_id"),
                (int) number(row, "attempts", 0), Boolean.parseBoolean(value(row, "published")),
                value(row, "source_profile"));
    }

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

    private static String formatDuration(long seconds) {
        if (seconds < 0) {
            return "";
        }
        return String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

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

    private static Map<String, String> ordered(List<String> fields, List<String> values) {
        Map<String, String> row = new LinkedHashMap<>();
        for (int index = 0; index < fields.size(); index++) {
            row.put(fields.get(index), values.get(index));
        }
        return row;
    }
}
