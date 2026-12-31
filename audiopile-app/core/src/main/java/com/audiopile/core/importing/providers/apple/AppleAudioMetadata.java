package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.ProviderTrack;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
/**
 * Pure parser for iTunes lookup answers, which describe Apple Music audio by id and hold the genre and album artist
 * that playlist pages lack. It has no network access and returns the same Track form as {@link ApplePlaylistMetadata}, including the {@code apple:} id, so audio imported
 * from a playlist and audio shared by link are recognized as the same one.
 */
final class AppleAudioMetadata {
    private AppleAudioMetadata() {}

    /**
     * Finds the requested song among the results. Other kinds (such as music videos) or an empty answer raise
     * SOURCE_UNAVAILABLE, and an answer that is not the expected JSON raises SOURCE_FORMAT_CHANGED.
     */
    static ProviderTrack parse(String url, String json) throws ImportFailure {
        String id = AppleMusicLinks.audioId(url);
        try {
            JSONArray results = new JSONObject(json).getJSONArray("results");
            for (int index = 0; index < results.length(); index++) {
                JSONObject item = results.getJSONObject(index);
                if (!"song".equals(item.optString("kind")) || !id.equals(item.optString("trackId"))) continue;
                long millis = item.optLong("trackTimeMillis", -1);
                return new ProviderTrack("apple:" + id, item.getString("trackName").strip(),
                        item.getString("artistName").strip(), item.optString("collectionName").strip(), 1,
                        millis < 0 ? -1 : millis / 1000, url,
                        item.optString("artworkUrl100").replace("100x100bb", "256x256bb"), "",
                        albumArtist(item), item.optString("primaryGenreName").strip());
            }
        } catch (JSONException changed) {
            throw ImportFailure.sourceFormatChanged("The Apple Music audio data could not be parsed.");
        }
        throw ImportFailure.sourceUnavailable("Apple Music has no public data for this audio.");
    }

    /**
     * Returns the tracks in the same order, with the album artist and genre of every song found in the answer.
     * Tracks without a result are returned as they are.
     */
    static List<ProviderTrack> addDetails(List<ProviderTrack> tracks, String json) throws JSONException {
        Map<String, JSONObject> songs = new HashMap<>();
        JSONArray results = new JSONObject(json).getJSONArray("results");
        for (int index = 0; index < results.length(); index++) {
            JSONObject item = results.getJSONObject(index);
            if ("song".equals(item.optString("kind"))) songs.put("apple:" + item.optString("trackId"), item);
        }
        return tracks.stream().map(track -> {
            JSONObject song = songs.get(track.trackId());
            return song == null ? track : track.withDetails(
                    track.album().isBlank() ? song.optString("collectionName").strip() : track.album(),
                    albumArtist(song), song.optString("primaryGenreName").strip());
        }).toList();
    }

    /** Returns the album's artist, which the answer names separately only when it differs from the song's artist. */
    private static String albumArtist(JSONObject song) {
        String album = song.optString("collectionArtistName").strip();
        return album.isEmpty() ? song.optString("artistName").strip() : album;
    }
}
