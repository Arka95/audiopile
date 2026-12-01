package com.audiopile.app.importing.providers.youtube;

import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.RemoteTrack;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Converts flat yt-dlp playlist metadata into attributed, portable tracks without media execution. */
final class YouTubePlaylistMetadata {
    private YouTubePlaylistMetadata() {}

    /** Validate playlist identity and preserve repeated available videos in their original order.
     * Private/deleted entries and exposed-count limits retain the source total as a partial snapshot.
     */
    static RemotePlaylist parse(String url, String json) throws ImportFailure {
        try {
            JSONObject root = new JSONObject(json);
            JSONArray entries = root.optJSONArray("entries");
            String title = root.optString("title", "");
            if (!"playlist".equals(root.optString("_type"))
                    || !YouTubeLinks.playlistId(url).equals(root.optString("id"))
                    || title.isBlank() || entries == null) {
                throw ImportFailure.sourceUnavailable("The YouTube playlist metadata is incomplete or mismatched.");
            }
            List<RemoteTrack> tracks = new ArrayList<>();
            for (int index = 0; index < entries.length(); index++) {
                RemoteTrack track = track(entries.optJSONObject(index), index + 1);
                if (track != null) tracks.add(track);
            }
            int total = root.optInt("playlist_count", -1);
            if (total < -1 || (total >= 0 && total < entries.length())) {
                throw ImportFailure.sourceUnavailable("The YouTube playlist count is inconsistent.");
            }
            return new RemotePlaylist(url, title, tracks, total >= 0 && total == tracks.size(), total);
        } catch (JSONException | IllegalArgumentException exception) {
            throw ImportFailure.sourceUnavailable("The YouTube playlist metadata is invalid.");
        }
    }

    private static RemoteTrack track(JSONObject entry, int position) {
        if (entry == null || "playlist".equals(entry.optString("_type"))) return null;
        String title = entry.optString("title", "");
        String availability = entry.optString("availability", "");
        if (title.isBlank() || Set.of("[private video]", "[deleted video]").contains(title.toLowerCase(Locale.ROOT))
                || Set.of("private", "needs_auth", "premium_only", "subscriber_only").contains(availability)) {
            return null;
        }
        try {
            String id = entry.optString("id", "");
            return new RemoteTrack(YouTubeLinks.songId(id), title, artist(entry), entry.optString("album", ""),
                    position, entry.optLong("duration", -1), YouTubeLinks.songUrl(id));
        } catch (IllegalArgumentException unavailable) {
            return null;
        }
    }

    private static String artist(JSONObject entry) {
        JSONArray artists = entry.optJSONArray("artists");
        List<String> names = new ArrayList<>();
        if (artists != null) {
            for (int index = 0; index < artists.length(); index++) {
                if (artists.opt(index) instanceof String name && !name.isBlank()) names.add(name);
            }
        }
        if (!names.isEmpty()) return String.join(", ", names);
        for (String field : List.of("artist", "uploader", "channel")) {
            String value = entry.optString(field, "");
            if (!value.isBlank()) return value;
        }
        return "";
    }
}
