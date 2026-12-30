package com.audiopile.core.store;

import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** Stable CSV columns shared with the desktop tool, plus checkpoint fields for both backends. */
public final class StoreColumns {
    public static final List<String> PLAYLISTS = List.of(
            "playlist_name", "playlist_url", "document_uri", "count_verified", "expected_count", "updated_at",
            "playlist_type", "last_synced_at");
    public static final List<String> TRACKS = List.of(
            "song_id", "song_title", "artist_name", "album_name", "playlist_name",
            "playlist_position", "duration", "song_url", "playlist_url", "source_profile",
            "youtube_url", "song_key", "local_path", "status", "error_code", "return_code",
            "attempt_run_id", "attempts", "published", "artwork_url", "playlist_artwork_url");

    private StoreColumns() {}

    public static Map<String, String> row(StoredPlaylist playlist) {
        return ordered(PLAYLISTS, List.of(playlist.name(), playlist.url(), playlist.documentUri(),
                Boolean.toString(playlist.countVerified()), Integer.toString(playlist.expectedCount()),
                Long.toString(playlist.updatedAt()), playlist.type().name(), Long.toString(playlist.lastSyncedAt())));
    }

    public static Map<String, String> row(StoredTrack stored, String playlistName) {
        ProviderTrack track = stored.track();
        return ordered(TRACKS, List.of(track.trackId(), track.title(), track.artist(), track.album(),
                playlistName, Integer.toString(track.position()), formatDuration(track.durationSeconds()),
                track.trackUrl(), stored.playlistUrl(), stored.sourceProfile(), stored.youtubeUrl(), stored.key(),
                stored.localPath(), stored.status(), stored.errorCode(), Integer.toString(stored.returnCode()),
                stored.attemptRunId(), Integer.toString(stored.attempts()), Boolean.toString(stored.published()),
                track.coverArtUrl(), track.playlistCoverArtUrl()));
    }

    public static StoredPlaylist playlist(Map<String, String> row) {
        return new StoredPlaylist(value(row, "playlist_url"), value(row, "playlist_name"),
                value(row, "document_uri"), Boolean.parseBoolean(value(row, "count_verified")),
                (int) number(row, "expected_count", -1), number(row, "updated_at", 0), playlistType(row),
                number(row, "last_synced_at", 0));
    }

    private static Provider playlistType(Map<String, String> row) {
        try {
            Provider stored = Provider.valueOf(value(row, "playlist_type"));
            if (stored != Provider.UNKNOWN) return stored;
        } catch (IllegalArgumentException ignored) {
            // Legacy files have no provider column; newer unknown values remain readable.
        }
        return StoredPlaylist.inferType(value(row, "playlist_url"));
    }

    /** Read legacy rows as pending imports when the checkpoint columns are absent.
     * The caller supplies an occurrence key so repeated tracks retain distinct membership.
     */
    public static StoredTrack track(Map<String, String> row, String defaultKey) {
        ProviderTrack track = new ProviderTrack(value(row, "song_id"), value(row, "song_title"),
                value(row, "artist_name"), value(row, "album_name"),
                (int) number(row, "playlist_position", 0), duration(value(row, "duration")),
                value(row, "song_url"), value(row, "artwork_url"), value(row, "playlist_artwork_url"));
        String key = value(row, "song_key");
        String status = value(row, "status");
        return new StoredTrack(key.isBlank() ? defaultKey : key, value(row, "playlist_url"), track,
                value(row, "youtube_url"), value(row, "local_path"),
                status.isBlank() ? StoredTrack.PENDING : status, value(row, "error_code"),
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
