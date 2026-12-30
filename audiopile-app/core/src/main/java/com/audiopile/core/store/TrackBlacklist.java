package com.audiopile.core.store;

import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** Portable, library-wide exclusions for tracks deliberately deleted by the user. */
public final class TrackBlacklist {
    public static final String FILE = "blacklisted.csv";
    private static final List<String> COLUMNS = List.of("song_id", "song_title", "artist_name");
    private final Map<String, ProviderTrack> tracks = new LinkedHashMap<>();

    public TrackBlacklist(String text) throws IOException {
        for (Map<String, String> row : CsvCodec.read(text, COLUMNS)) {
            ProviderTrack track = new ProviderTrack(row.get("song_id"), row.get("song_title"),
                    row.get("artist_name"), "", 0, -1, "");
            if (track.trackId().isBlank() && track.title().isBlank()) {
                throw new IOException("A blacklisted track needs an ID or title.");
            }
            add(track);
        }
    }

    /** Match source IDs first, using title/artist only for exclusions without an ID.
     * Metadata-only exclusions also cover newly discovered provider IDs.
     */
    public boolean contains(ProviderTrack track) {
        if (tracks.containsKey(track.identity())) return true;
        ProviderTrack metadata = new ProviderTrack("", track.title(), track.artist(), "", 0, -1, "");
        if (!track.title().isBlank() && tracks.containsKey(metadata.identity())) return true;
        return track.trackId().isBlank() && tracks.values().stream().anyMatch(blocked -> blocked.matches(track));
    }

    public void add(ProviderTrack track) {
        if (!track.trackId().isBlank() || !track.title().isBlank()) tracks.put(track.identity(), track);
    }

    public String text() {
        List<Map<String, String>> rows = new ArrayList<>();
        for (ProviderTrack track : tracks.values()) {
            rows.add(Map.of("song_id", track.trackId(), "song_title", track.title(), "artist_name", track.artist()));
        }
        return CsvCodec.write(COLUMNS, rows);
    }
}
