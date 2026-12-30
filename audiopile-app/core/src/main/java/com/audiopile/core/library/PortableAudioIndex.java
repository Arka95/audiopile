package com.audiopile.core.library;

import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
/** Authoritative data/downloaded.json tracker with verified legacy migration and audio tag discovery. */
public final class PortableAudioIndex {
    public record Cached(ProviderTrack track, String path, String youtubeUrl) {}
    interface IStorage {
        Optional<String> readCurrent() throws IOException;
        Optional<String> readLegacy() throws IOException;
        void writeCurrent(String text) throws IOException;
        void deleteLegacy() throws IOException;
        List<Cached> discover() throws IOException;
    }
    private static final String TRACKER = "downloaded.json";
    private static final String MUSIC_PREFIX = "../Music/";
    private static final String TRACK_KEY = "song"; // saved name in existing downloaded.json files
    private final IStorage storage;
    private final Map<String, Cached> entries = new LinkedHashMap<>();

    public PortableAudioIndex(ILibraryRoot root) throws IOException {
        this(new IStorage() {
            public Optional<String> readCurrent() throws IOException { return root.readMetadata(ILibraryRoot.DATA, TRACKER); }
            public Optional<String> readLegacy() throws IOException { return root.readMetadata(ILibraryRoot.MUSIC, TRACKER); }
            public void writeCurrent(String text) throws IOException { root.writeMetadata(ILibraryRoot.DATA, TRACKER, text); }
            public void deleteLegacy() throws IOException { root.deleteMetadata(ILibraryRoot.MUSIC, TRACKER); }
            public List<Cached> discover() throws IOException { return seed(root); }
        });
    }

    /** Load or migrate authoritative records without rescanning existing attributed audio.
     * Merge legacy paths with current entries winning conflicts; verify the new file before deletion.
     */
    PortableAudioIndex(IStorage storage) throws IOException {
        this.storage = storage;
        Optional<String> current = storage.readCurrent();
        Optional<String> legacy = storage.readLegacy();
        if (legacy.isPresent()) load(legacy.get());
        if (current.isPresent()) load(current.get());
        if (legacy.isPresent()) {
            String migrated = save();
            if (!storage.readCurrent().filter(migrated::equals).isPresent()) {
                throw new IOException("Unable to verify the migrated download tracker.");
            }
            storage.deleteLegacy();
        } else if (current.isEmpty()) {
            for (Cached cached : storage.discover()) entries.put(cached.path(), cached);
            save();
        }
    }

    /** Trust existing attributed downloads by the same ID-first policy as Python.
     * Tracker hits do not trigger downloads, tag changes, or existence checks.
     */
    public Cached find(ProviderTrack track) {
        for (Cached cached : entries.values()) {
            if (cached.track().matches(track)) {
                return cached;
            }
        }
        return null;
    }

    public void remember(ProviderTrack track, String relativePlaylistPath, String youtubeUrl) throws IOException {
        if (!relativePlaylistPath.regionMatches(true, 0, "../Music/", 0, "../Music/".length())) {
            throw new IOException("The downloaded track is outside Music.");
        }
        String path = relativePlaylistPath.substring("../Music/".length());
        validate(path);
        entries.put(path, new Cached(track, path, youtubeUrl));
        save();
    }

    public void reconcile(IPlaylistStore store) throws IOException {
        for (StoredPlaylist playlist : store.playlists()) {
            for (StoredTrack stored : store.tracks(playlist.url())) {
                if (StoredTrack.DOWNLOADED.equals(stored.status())
                        && stored.localPath().regionMatches(true, 0, MUSIC_PREFIX, 0, MUSIC_PREFIX.length())) {
                    String path = stored.localPath().substring(MUSIC_PREFIX.length());
                    validate(path);
                    entries.put(path, new Cached(stored.track(), path, stored.youtubeUrl()));
                }
            }
        }
        save();
    }

    /** Remove every attribution for a deleted file without rediscovering or reading audio.
     * Other records and their extra metadata remain intact in the portable tracker.
     */
    static String withoutPath(String text, String playlistPath) throws IOException {
        if (!playlistPath.regionMatches(true, 0, "../Music/", 0, "../Music/".length())) {
            throw new IOException("The deleted track is outside Music.");
        }

        String path = playlistPath.substring("../Music/".length());
        validate(path);
        try {
            JSONArray records = new JSONArray(text);
            JSONArray retained = new JSONArray();
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.getJSONObject(index);
                if (!pathKey(record.getString("path")).equals(pathKey(path))) {
                    retained.put(record);
                }
            }
            return retained.toString(2);
        } catch (JSONException exception) {
            throw new IOException("The download tracker cannot be updated.", exception);
        }
    }

    /** Recover all source identities attributed to a file before its tracker records are removed.
     * Both current and legacy tracker snapshots can supply IDs when store membership is gone.
     */
    static List<ProviderTrack> tracksAtPath(String text, String playlistPath) throws IOException {
        if (!playlistPath.regionMatches(true, 0, "../Music/", 0, "../Music/".length())) {
            throw new IOException("The deleted track is outside Music.");
        }
        String path = playlistPath.substring("../Music/".length());
        validate(path);
        List<ProviderTrack> tracks = new ArrayList<>();
        try {
            JSONArray records = new JSONArray(text);
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.getJSONObject(index);
                if (!pathKey(record.getString("path")).equals(pathKey(path))) continue;
                JSONObject saved = record.getJSONObject(TRACK_KEY);
                tracks.add(new ProviderTrack(saved.optString("song_id"), saved.optString("title"),
                        saved.optString("artist"), saved.optString("album"), 0, -1, ""));
            }
            return tracks;
        } catch (JSONException exception) {
            throw new IOException("The download tracker cannot be read.", exception);
        }
    }

    private void load(String text) throws IOException {
        try {
            JSONArray records = new JSONArray(text);
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.getJSONObject(index);
                String path = record.getString("path").replace('\\', '/');
                validate(path);
                JSONObject saved = record.getJSONObject(TRACK_KEY);
                ProviderTrack track = new ProviderTrack(saved.optString("song_id"), saved.optString("title"),
                        saved.optString("artist"), saved.optString("album"), 0,
                        saved.optLong("duration_seconds", -1), "");
                entries.put(path, new Cached(track, path, saved.optString("youtube_url")));
            }
        } catch (JSONException exception) {
            throw new IOException("The existing downloaded.json tracker is malformed.", exception);
        }
    }

    private static List<Cached> seed(ILibraryRoot root) throws IOException {
        List<Cached> result = new ArrayList<>();
        Pattern identifier = Pattern.compile("\\[([A-Za-z0-9_-]{11})]");
        for (String audioPath : root.audioPaths()) {
            if (!audioPath.startsWith(MUSIC_PREFIX)) throw new IOException("Audio paths must start with " + MUSIC_PREFIX);
            try (InputStream input = root.openAudio(audioPath)) {
                AudioMetadata.Tags tags = AudioMetadata.read(input, audioPath);
                if (tags.trackId().isBlank() && tags.title().isBlank()) {
                    continue;
                }
                String url = tags.youtubeUrl();
                if (url.isBlank()) {
                    Matcher matcher = identifier.matcher(audioPath);
                    while (matcher.find()) {
                        url = "https://www.youtube.com/watch?v=" + matcher.group(1);
                    }
                }
                ProviderTrack track = new ProviderTrack(
                        tags.trackId(), tags.title(), tags.artist(), tags.album(), 0, -1, "");
                result.add(new Cached(track, audioPath.substring(MUSIC_PREFIX.length()), url));
            } catch (IOException ignored) {
                // Untagged or damaged audio is not registered as a completed download.
            }
        }
        return result;
    }

    private String save() throws IOException {
        try {
            JSONArray records = new JSONArray();
            for (Cached entry : entries.values()) {
                ProviderTrack track = entry.track();
                JSONObject saved = new JSONObject()
                        .put("title", track.title()).put("artist", track.artist()).put("album", track.album())
                        .put("song_id", track.trackId()).put("youtube_url", entry.youtubeUrl())
                        .put("duration_seconds", track.durationSeconds() < 0 ? JSONObject.NULL : track.durationSeconds());
                records.put(new JSONObject().put("path", entry.path()).put(TRACK_KEY, saved));
            }
            String text = records.toString(2);
            storage.writeCurrent(text);
            return text;
        } catch (JSONException exception) {
            throw new IOException("Unable to serialize download attribution.", exception);
        }
    }

    /** Compares library paths ignoring case, slash direction and surrounding whitespace. */
    public static String pathKey(String path) {
        return path.replace('\\', '/').strip().toLowerCase(Locale.ROOT);
    }

    private static void validate(String path) throws IOException {
        if (path.isBlank() || path.startsWith("/") || path.contains(":")
                || java.util.Arrays.asList(path.split("/")).contains("..")) {
            throw new IOException("Download tracker paths must remain inside Music.");
        }
    }
}
