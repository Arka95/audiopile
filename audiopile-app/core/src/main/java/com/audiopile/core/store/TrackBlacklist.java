package com.audiopile.core.store;

import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/**
 * Library-wide exclusions for tracks the user deliberately deleted, persisted in {@code blacklisted.csv}.
 *
 * <p>Entries are matched by provider track ID, by title and artist, or (for entries with no ID) by the looser
 * track-matching rule, so a deleted track stays deleted even if the provider later reports a new ID. Mutable and
 * not thread-safe; the owner serializes access and writes {@link #text()} back to the drive.
 */
public final class TrackBlacklist {
    /** Name of the exclusion file inside the library folder. */
    public static final String FILE = "blacklisted.csv";
    private static final List<String> COLUMNS = List.of("song_id", "song_title", "artist_name");
    private final Map<String, ProviderTrack> tracks = new LinkedHashMap<>();

    /**
     * Parses the CSV text (empty text means no exclusions).
     *
     * @throws IOException on malformed CSV, missing columns, or a row with neither song ID nor title
     */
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

    /**
     * Tells whether the track is excluded. Checks in order: the same identity (ID, else metadata); the
     * title-and-artist identity, so entries saved without an ID also cover newly discovered provider IDs; and,
     * only when the queried track itself has no ID, a scan with the looser {@code matches} rule.
     */
    public boolean contains(ProviderTrack track) {
        if (tracks.containsKey(track.identity())) return true;
        ProviderTrack metadata = new ProviderTrack("", track.title(), track.artist(), "", 0, -1, "");
        if (!track.title().isBlank() && tracks.containsKey(metadata.identity())) return true;
        return track.trackId().isBlank() && tracks.values().stream().anyMatch(blocked -> blocked.matches(track));
    }

    /** Adds an exclusion keyed by the track's identity (replacing an equal one); a track with neither ID nor title is ignored because it could match everything. */
    public void add(ProviderTrack track) {
        if (!track.trackId().isBlank() || !track.title().isBlank()) tracks.put(track.identity(), track);
    }

    /** Serializes all exclusions, in insertion order, to the CSV text for {@link #FILE}. */
    public String text() {
        List<Map<String, String>> rows = new ArrayList<>();
        for (ProviderTrack track : tracks.values()) {
            rows.add(Map.of("song_id", track.trackId(), "song_title", track.title(), "artist_name", track.artist()));
        }
        return CsvCodec.write(COLUMNS, rows);
    }
}
