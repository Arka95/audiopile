package com.audiopile.app.data.storage;

import com.audiopile.app.importing.audio.AudioMetadata;
import com.audiopile.app.importing.RemoteTrack;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Authoritative data/downloaded.json tracker with verified legacy migration and audio tag discovery. */
public final class PortableAudioIndex {
    public record Cached(RemoteTrack track, String path, String youtubeUrl) {}
    interface Storage {
        Optional<String> readCurrent() throws IOException;
        Optional<String> readLegacy() throws IOException;
        void writeCurrent(String text) throws IOException;
        void deleteLegacy() throws IOException;
        List<Cached> discover() throws IOException;
    }
    private static final String TRACKER = "downloaded.json";
    private final Storage storage;
    private final Map<String, Cached> entries = new LinkedHashMap<>();

    public PortableAudioIndex(LibraryFiles files) throws IOException {
        this(new Storage() {
            public Optional<String> readCurrent() throws IOException { return files.readMetadata("data", TRACKER); }
            public Optional<String> readLegacy() throws IOException { return files.readMetadata("Music", TRACKER); }
            public void writeCurrent(String text) throws IOException { files.writeMetadata("data", TRACKER, text); }
            public void deleteLegacy() throws IOException { files.deleteMetadata("Music", TRACKER); }
            public List<Cached> discover() throws IOException { return seed(files); }
        });
    }

    /** Load or migrate authoritative records without rescanning existing attributed audio.
     * Merge legacy paths with current entries winning conflicts; verify the new file before deletion.
     */
    PortableAudioIndex(Storage storage) throws IOException {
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
    public Cached find(RemoteTrack track) {
        for (Cached cached : entries.values()) {
            if (cached.track().matches(track)) {
                return cached;
            }
        }
        return null;
    }

    public void remember(RemoteTrack track, String relativePlaylistPath, String youtubeUrl) throws IOException {
        if (!relativePlaylistPath.regionMatches(true, 0, "../Music/", 0, "../Music/".length())) {
            throw new IOException("The downloaded song is outside Music.");
        }
        String path = relativePlaylistPath.substring("../Music/".length());
        validate(path);
        entries.put(path, new Cached(track, path, youtubeUrl));
        save();
    }

    public void reconcile(com.audiopile.app.data.catalog.CatalogStore store) throws IOException {
        for (com.audiopile.app.data.catalog.CatalogPlaylist playlist : store.playlists()) {
            for (com.audiopile.app.data.catalog.CatalogSong song : store.songs(playlist.url())) {
                if (com.audiopile.app.data.catalog.CatalogSong.DOWNLOADED.equals(song.status())
                        && song.localPath().regionMatches(true, 0, "../Music/", 0, "../Music/".length())) {
                    String path = song.localPath().substring("../Music/".length());
                    validate(path);
                    entries.put(path, new Cached(song.track(), path, song.youtubeUrl()));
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
            throw new IOException("The deleted song is outside Music.");
        }

        String path = playlistPath.substring("../Music/".length());
        validate(path);
        try {
            JSONArray records = new JSONArray(text);
            JSONArray retained = new JSONArray();
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.getJSONObject(index);
                if (!SongDeletion.pathKey(record.getString("path")).equals(SongDeletion.pathKey(path))) {
                    retained.put(record);
                }
            }
            return retained.toString(2);
        } catch (JSONException exception) {
            throw new IOException("The download tracker cannot be updated.", exception);
        }
    }

    /** Recover all source identities attributed to a file before its tracker records are removed.
     * Both current and legacy tracker snapshots can supply IDs when catalog membership is gone.
     */
    static List<RemoteTrack> tracksAtPath(String text, String playlistPath) throws IOException {
        if (!playlistPath.regionMatches(true, 0, "../Music/", 0, "../Music/".length())) {
            throw new IOException("The deleted song is outside Music.");
        }
        String path = playlistPath.substring("../Music/".length());
        validate(path);
        List<RemoteTrack> tracks = new ArrayList<>();
        try {
            JSONArray records = new JSONArray(text);
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.getJSONObject(index);
                if (!SongDeletion.pathKey(record.getString("path")).equals(SongDeletion.pathKey(path))) continue;
                JSONObject song = record.getJSONObject("song");
                tracks.add(new RemoteTrack(song.optString("song_id"), song.optString("title"),
                        song.optString("artist"), song.optString("album"), 0, -1, ""));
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
                JSONObject song = record.getJSONObject("song");
                RemoteTrack track = new RemoteTrack(song.optString("song_id"), song.optString("title"),
                        song.optString("artist"), song.optString("album"), 0,
                        song.optLong("duration_seconds", -1), "");
                entries.put(path, new Cached(track, path, song.optString("youtube_url")));
            }
        } catch (JSONException exception) {
            throw new IOException("The existing downloaded.json tracker is malformed.", exception);
        }
    }

    private static List<Cached> seed(LibraryFiles files) throws IOException {
        List<Cached> result = new ArrayList<>();
        Pattern identifier = Pattern.compile("\\[([A-Za-z0-9_-]{11})]");
        for (LibraryFiles.AudioFile file : files.audioFiles()) {
            try (InputStream input = files.open(file)) {
                AudioMetadata.Tags tags = AudioMetadata.read(input, file.path());
                if (tags.songId().isBlank() && tags.title().isBlank()) {
                    continue;
                }
                String url = tags.youtubeUrl();
                if (url.isBlank()) {
                    Matcher matcher = identifier.matcher(file.path());
                    while (matcher.find()) {
                        url = "https://www.youtube.com/watch?v=" + matcher.group(1);
                    }
                }
                RemoteTrack track = new RemoteTrack(
                        tags.songId(), tags.title(), tags.artist(), tags.album(), 0, -1, "");
                result.add(new Cached(track, file.path(), url));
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
                RemoteTrack track = entry.track();
                JSONObject song = new JSONObject()
                        .put("title", track.title()).put("artist", track.artist()).put("album", track.album())
                        .put("song_id", track.songId()).put("youtube_url", entry.youtubeUrl())
                        .put("duration_seconds", track.durationSeconds() < 0 ? JSONObject.NULL : track.durationSeconds());
                records.put(new JSONObject().put("path", entry.path()).put("song", song));
            }
            String text = records.toString(2);
            storage.writeCurrent(text);
            return text;
        } catch (JSONException exception) {
            throw new IOException("Unable to serialize download attribution.", exception);
        }
    }

    private static void validate(String path) throws IOException {
        if (path.isBlank() || path.startsWith("/") || path.contains(":")
                || java.util.Arrays.asList(path.split("/")).contains("..")) {
            throw new IOException("Download tracker paths must remain inside Music.");
        }
    }
}
