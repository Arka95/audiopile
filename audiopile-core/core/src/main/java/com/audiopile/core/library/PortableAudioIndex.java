package com.audiopile.core.library;

import com.audiopile.core.interfaces.AudioPaths;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
/**
 * Authoritative record of which audio files were downloaded for which tracks, kept in
 * {@code data/downloaded.json} inside the library root.
 *
 * <p>Lets an import reuse existing audio instead of downloading it again. Opening it migrates the older copy kept
 * next to the music (verified before the old one is deleted), then adds audio that is in the library but not in
 * the record, such as files copied in from another device, by reading the track ID from its tags. Audio already
 * recorded is not read again. Not thread-safe: callers must hold the
 * owner's lock around every call after construction. Every change rewrites the whole file through the storage.
 */
public final class PortableAudioIndex {
    /**
     * One indexed audio file.
     *
     * @param track metadata the audio was saved for
     * @param path location relative to the music folder, without the audio path prefix, using forward slashes
     * @param youtubeUrl address the audio came from (saved name), empty if unknown
     */
    public record Cached(ProviderTrack track, String path, String youtubeUrl) {}

    /** Storage seam for the index file, so tests and hosts can supply file access; all methods may block on I/O. */
    interface IStorage {
        /** Returns the text of the current index file, or empty when it does not exist. */
        Optional<String> readCurrent() throws IOException;
        /** Returns the text of the legacy index next to the music, or empty when it does not exist. */
        Optional<String> readLegacy() throws IOException;
        /** Replaces the current index file with the given text. */
        void writeCurrent(String text) throws IOException;
        /** Removes the legacy index file; called only after the migrated copy has been verified. */
        void deleteLegacy() throws IOException;
        /** Reads the tags of library audio whose {@link #pathKey} is not in {@code known} and returns its entries; untagged or damaged files are skipped. */
        List<Cached> discover(Set<String> known) throws IOException;
    }
    private static final String TRACKER = "downloaded.json";
    private static final String TRACK_KEY = "song"; // saved name in existing downloaded.json files
    private final IStorage storage;
    private final Map<String, Cached> entries = new LinkedHashMap<>();

    /** Opens the index stored in the given library root (current file in the data folder, legacy file in the music folder). */
    public PortableAudioIndex(ILibraryRoot root) throws IOException {
        this(new IStorage() {
            public Optional<String> readCurrent() throws IOException { return root.readMetadata(ILibraryRoot.DATA, TRACKER); }
            public Optional<String> readLegacy() throws IOException { return root.readMetadata(ILibraryRoot.MUSIC, TRACKER); }
            public void writeCurrent(String text) throws IOException { root.writeMetadata(ILibraryRoot.DATA, TRACKER, text); }
            public void deleteLegacy() throws IOException { root.deleteMetadata(ILibraryRoot.MUSIC, TRACKER); }
            public List<Cached> discover(Set<String> known) throws IOException { return unrecorded(root, known); }
        });
    }

    /**
     * Loads or migrates the records, then adds library audio they do not list. Legacy entries load first so
     * current entries win conflicts; if a legacy file existed, the merged result is written and read back to
     * verify before the legacy file is deleted. The index is saved only when something was added or no file existed.
     *
     * @throws IOException if a file is malformed, an entry path escapes the music folder, the migrated file cannot
     *         be verified, or the library cannot be listed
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
        }
        Set<String> known = new HashSet<>();
        for (String path : entries.keySet()) known.add(pathKey(path));
        List<Cached> added = storage.discover(known);
        for (Cached cached : added) entries.put(cached.path(), cached);
        if (!added.isEmpty() || (current.isEmpty() && legacy.isEmpty())) save();
    }

    /**
     * Returns the indexed audio for a track using {@link ProviderTrack#matches} (ID when the request has one,
     * otherwise normalised title and artist), or null. Trusts the index: it does not check that the file still
     * exists, re-tag it or trigger a download.
     */
    public Cached find(ProviderTrack track) {
        for (Cached cached : entries.values()) {
            if (cached.track().matches(track)) {
                return cached;
            }
        }
        return null;
    }

    /**
     * Records a newly saved audio file for the track and persists the whole index. The path arrives in playlist
     * form (with the audio prefix), is stored without it, and must stay inside the music folder.
     *
     * @throws IOException if the path is not an audio path or escapes the music folder, or the write fails
     */
    public void remember(ProviderTrack track, String relativePlaylistPath, String youtubeUrl) throws IOException {
        if (!AudioPaths.isAudioPath(relativePlaylistPath)) {
            throw new IOException("The downloaded track is outside Music.");
        }
        String path = AudioPaths.stripPrefix(relativePlaylistPath);
        validate(path);
        entries.put(path, new Cached(track, path, youtubeUrl));
        save();
    }

    /** Adds an entry for every store track that is downloaded with an audio path (store data wins over older entries for the same path), then persists the index once; used at finalization to catch checkpoints whose index write failed. */
    public void reconcile(IPlaylistStore store) throws IOException {
        for (StoredPlaylist playlist : store.playlists()) {
            for (StoredTrack stored : store.tracks(playlist.url())) {
                if (StoredTrack.DOWNLOADED.equals(stored.status()) && AudioPaths.isAudioPath(stored.localPath())) {
                    String path = AudioPaths.stripPrefix(stored.localPath());
                    validate(path);
                    entries.put(path, new Cached(stored.track(), path, stored.youtubeUrl()));
                }
            }
        }
        save();
    }

    /**
     * Returns the index text with every record for the given audio path removed, leaving other records and their
     * extra fields intact; used when an Audio is deleted. Paths are compared ignoring letter case and separator style.
     * Does not read or rewrite any file.
     *
     * @throws IOException if the path is not an audio path or unsafe, or the text is not valid index JSON
     */
    public static String withoutPath(String text, String audioPath) throws IOException {
        String path = musicRelative(audioPath, "The deleted Audio is outside Music.");
        try {
            JSONArray records = new JSONArray(text);
            JSONArray retained = new JSONArray();
            for (int index = 0; index < records.length(); index++) {
                JSONObject record = records.getJSONObject(index);
                if (!pathKey(record.getString("path")).equals(pathKey(path))) retained.put(record);
            }
            return retained.toString(2);
        } catch (JSONException exception) {
            throw new IOException("The download tracker cannot be updated.", exception);
        }
    }

    /**
     * Returns the track identities (ID, title, artist, album only) recorded for the given audio path, so they can be
     * blacklisted or restored after the record is removed; used when an Audio is deleted. Paths are compared like
     * in {@link #withoutPath}. Does not read or rewrite any file.
     *
     * @throws IOException if the path is not an audio path or unsafe, or the text is not valid index JSON
     */
    public static List<ProviderTrack> tracksAtPath(String text, String audioPath) throws IOException {
        String path = musicRelative(audioPath, "The deleted Audio is outside Music.");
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

    /** Checks the audio prefix and path safety and returns the Music-relative part; throws with the given message when outside Music. */
    private static String musicRelative(String audioPath, String outsideMessage) throws IOException {
        if (!AudioPaths.isAudioPath(audioPath)) throw new IOException(outsideMessage);
        String path = AudioPaths.stripPrefix(audioPath);
        validate(path);
        return path;
    }

    /** Normalises a path for comparison: forward slashes, trimmed, lower case. */
    private static String pathKey(String path) {
        return path.replace('\\', '/').strip().toLowerCase(java.util.Locale.ROOT);
    }

    /** Parses index JSON (an array of {@code path} plus a {@code song} object) into entries keyed by normalised path; later records replace earlier ones for the same path. Throws if the JSON is malformed or a path is unsafe. */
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

    /**
     * Builds entries from the tags of every audio file in the root that is not in {@code known}. A file with neither
     * track ID nor title in its tags is skipped; the source address comes from the tags, else from an 11-character {@code [id]} in the file name.
     */
    private static List<Cached> unrecorded(ILibraryRoot root, Set<String> known) throws IOException {
        List<Cached> result = new ArrayList<>();
        Pattern identifier = Pattern.compile("\\[([A-Za-z0-9_-]{11})]");
        for (String audioPath : root.audioPaths()) {
            if (!audioPath.startsWith(AudioPaths.PREFIX)) {
                throw new IOException("Audio paths must start with " + AudioPaths.PREFIX);
            }
            if (known.contains(pathKey(AudioPaths.stripPrefix(audioPath)))) continue;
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
                result.add(new Cached(track, AudioPaths.stripPrefix(audioPath), url));
            } catch (IOException ignored) {
                // Untagged or damaged audio is not registered as a completed download.
            }
        }
        return result;
    }

    /** Serializes all entries as indented JSON (null duration when unknown), writes it as the current index file and returns the exact text so callers can verify what was stored. */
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

    /** Rejects blank, absolute, drive-qualified or {@code ..} paths so an index entry can never point outside the music folder. */
    private static void validate(String path) throws IOException {
        if (path.isBlank() || path.startsWith("/") || path.contains(":")
                || java.util.Arrays.asList(path.split("/")).contains("..")) {
            throw new IOException("Download tracker paths must remain inside Music.");
        }
    }
}
