package com.audiopile.app.recommendations;

import com.audiopile.core.importing.providers.youtube.YouTubeLinks;
import com.audiopile.core.model.StableIds;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicLong;

/** Retains each playlist's bounded ordered recommendations and history in private atomic files.
 * Identity is library root plus exact document URI; only recorded replacement aliases can migrate it.
 */
public final class RecommendationSnapshots {
    public record Snapshot(RecommendationBatches.Saved batches, int round, boolean partial,
                           boolean successful, long revision) {
        public Snapshot(RecommendationBatches.Saved batches, int round, boolean partial, boolean successful) {
            this(batches, round, partial, successful, nextRevision());
        }
    }
    private static final Object LOCK = new Object();
    private static final long MAX_BYTES = 4L * 1024 * 1024;
    private static final AtomicLong REVISION = new AtomicLong();
    private final File directory;

    public RecommendationSnapshots(File directory) { this.directory = directory; }

    public static long nextRevision() {
        return REVISION.updateAndGet(previous -> Math.max(System.currentTimeMillis(), previous + 1));
    }

    /** Fetch only for an identity with no prior attempt; a failed first attempt requires explicit Refresh. */
    public Snapshot loadOrFetch(String root, String uri, Map<String, String> aliases,
            Callable<Snapshot> firstLoad) throws Exception {
        return loadOrFetch(root, uri, aliases,
                new RecommendationSettings(true, RecommendationSettings.DEFAULT_COUNT), firstLoad);
    }

    /** Disabled configuration may restore metadata but must never initialize or invoke a provider. */
    public Snapshot loadOrFetch(String root, String uri, Map<String, String> aliases,
            RecommendationSettings settings, Callable<Snapshot> firstLoad) throws Exception {
        if (!settings.enabled()) return load(root, uri, aliases);
        Snapshot saved;
        String identity = resolve(uri, aliases);
        synchronized (LOCK) {
            saved = load(root, uri, aliases);
            if (saved != null) return saved;
            save(root, identity, new Snapshot(new RecommendationBatches().save(), 0, false, false));
        }
        return refresh(root, identity, firstLoad);
    }

    /** Replace a list only after a successful explicit refresh; provider failures leave its file untouched. */
    public Snapshot refresh(String root, String uri, Callable<Snapshot> fetch) throws Exception {
        Snapshot successful = fetch.call();
        save(root, uri, successful);
        return load(root, uri, Map.of());
    }

    /** Restore one exact identity, following only its explicit URI aliases and migrating after a durable save. */
    public Snapshot load(String root, String uri, Map<String, String> aliases) throws IOException {
        synchronized (LOCK) {
            String current = resolve(uri, aliases);
            Set<String> identities = new LinkedHashSet<>();
            identities.add(current);
            for (String previous : aliases.keySet()) {
                if (current.equals(resolve(previous, aliases))) identities.add(previous);
            }
            boolean migrate = false;
            Snapshot result = null;
            for (String identity : identities) {
                File candidate = file(root, identity);
                if (!candidate.isFile()) continue;
                Snapshot value = read(candidate);
                result = result == null ? value : mergeRemovals(result, value);
                migrate |= !identity.equals(current);
            }
            if (result != null && migrate) {
                save(root, current, result);
                for (String identity : identities) {
                    if (!identity.equals(current)) Files.deleteIfExists(file(root, identity).toPath());
                }
                result = read(file(root, current));
            }
            return result;
        }
    }

    /** Commit metadata and monotonic removal history, preserving worker pruning against stale screen writes. */
    public void save(String root, String uri, Snapshot snapshot) throws IOException {
        synchronized (LOCK) {
            File target = file(root, uri);
            Snapshot previous = null;
            if (target.isFile()) {
                try { previous = read(target); } catch (IOException corrupt) { /* Explicit refresh replaces corruption. */ }
            }
            if (previous != null) snapshot = mergeRemovals(previous, snapshot);
            write(target, snapshot);
        }
    }

    /** Remove a successfully published track from every saved playlist in its library, even off-screen. */
    public void added(String root, OnlineTrack track) throws IOException {
        synchronized (LOCK) {
            File[] files = new File(directory, StableIds.hash(root)).listFiles(
                    (parent, name) -> name.endsWith(".json"));
            if (files == null) return;
            IOException failure = null;
            for (File file : files) {
                try {
                    Snapshot saved = read(file);
                    var batches = new RecommendationBatches(saved.batches().trackCount());
                    batches.restore(saved.batches());
                    batches.dismiss(track);
                    write(file, new Snapshot(batches.save(), saved.round(), saved.partial(),
                            saved.successful()));
                } catch (IOException unavailable) { failure = unavailable; }
            }
            if (failure != null) throw failure;
        }
    }

    private File file(String root, String uri) {
        return new File(new File(directory, StableIds.hash(root)), StableIds.hash(uri) + ".json");
    }

    private static Snapshot mergeRemovals(Snapshot previous, Snapshot incoming) {
        Set<String> dismissed = new LinkedHashSet<>(previous.batches().dismissed());
        dismissed.addAll(incoming.batches().dismissed());
        Set<String> seen = new LinkedHashSet<>(previous.batches().seen());
        seen.addAll(incoming.batches().seen());
        Snapshot latest = incoming.revision() > previous.revision() ? incoming : previous;
        var batches = new RecommendationBatches(latest.batches().trackCount());
        batches.restore(new RecommendationBatches.Saved(latest.batches().visible(), latest.batches().ranked(),
                List.copyOf(seen), List.copyOf(dismissed), latest.batches().trackCount()));
        batches.update(batches.pool());
        return new Snapshot(batches.save(), latest.round(), latest.partial(), latest.successful(), latest.revision());
    }

    private static String resolve(String uri, Map<String, String> aliases) throws IOException {
        Set<String> visited = new HashSet<>();
        while (aliases.containsKey(uri) && !uri.equals(aliases.get(uri))) {
            if (!visited.add(uri)) throw new IOException("Inconsistent playlist identity.");
            uri = aliases.get(uri);
        }
        return uri;
    }

    private static Snapshot read(File file) throws IOException {
        if (file.length() > MAX_BYTES) throw new IOException("Recommendation snapshot is too large.");
        try {
            JSONObject json = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            if (json.getInt("version") != 1) throw new IOException("Unsupported recommendation snapshot.");
            int count = json.optInt("count", RecommendationSettings.MAX_COUNT);
            var batches = new RecommendationBatches(count);
            batches.restore(new RecommendationBatches.Saved(tracks(json.getJSONArray("visible"), 8),
                    tracks(json.getJSONArray("ranked"), 256), strings(json.getJSONArray("seen")),
                    strings(json.getJSONArray("dismissed")), count));
            long revision = json.getLong("revision");
            REVISION.accumulateAndGet(revision, Math::max);
            return new Snapshot(batches.save(), Math.max(0, json.getInt("round")),
                    json.getBoolean("partial"), json.getBoolean("successful"), revision);
        } catch (JSONException | IllegalArgumentException invalid) {
            throw new IOException("Invalid recommendation snapshot.", invalid);
        }
    }

    /** Sync a complete replacement before atomic publication; incomplete writes never replace a valid list. */
    private static void write(File target, Snapshot saved) throws IOException {
        try {
            JSONObject json = new JSONObject().put("version", 1).put("round", saved.round())
                    .put("revision", saved.revision())
                    .put("count", saved.batches().trackCount())
                    .put("partial", saved.partial()).put("successful", saved.successful())
                    .put("visible", tracks(saved.batches().visible()))
                    .put("ranked", tracks(saved.batches().ranked()))
                    .put("seen", new JSONArray(saved.batches().seen()))
                    .put("dismissed", new JSONArray(saved.batches().dismissed()));
            byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_BYTES) throw new IOException("Recommendation snapshot is too large.");
            Files.createDirectories(target.getParentFile().toPath());
            File pending = new File(target.getParentFile(), target.getName() + ".part");
            try {
                try (var output = new FileOutputStream(pending)) {
                    output.write(bytes);
                    output.getFD().sync();
                }
                try {
                    Files.move(pending.toPath(), target.toPath(),
                            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (AtomicMoveNotSupportedException unsupported) {
                    Files.move(pending.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally { Files.deleteIfExists(pending.toPath()); }
        } catch (JSONException invalid) { throw new IOException("Invalid recommendation metadata.", invalid); }
    }

    private static JSONArray tracks(List<OnlineTrack> tracks) throws JSONException {
        JSONArray result = new JSONArray();
        for (OnlineTrack track : tracks) {
            result.put(new JSONObject().put("url", YouTubeLinks.canonicalVideo(track.url()))
                    .put("title", track.title()).put("artist", track.artist()).put("duration", track.durationSeconds())
                    .put("musicPresentation", track.musicPresentation()));
        }
        return result;
    }

    private static List<OnlineTrack> tracks(JSONArray array, int limit) throws JSONException {
        List<OnlineTrack> result = new ArrayList<>();
        for (int i = 0; i < Math.min(array.length(), limit); i++) {
            JSONObject track = array.getJSONObject(i);
            String title = track.getString("title");
            String artist = track.getString("artist");
            if (title.length() > 1024 || artist.length() > 1024) throw new JSONException("Invalid metadata length.");
            result.add(new OnlineTrack(YouTubeLinks.canonicalVideo(track.getString("url")),
                    title, artist, track.getLong("duration"), track.optBoolean("musicPresentation", false)));
        }
        return result;
    }

    private static List<String> strings(JSONArray array) throws JSONException {
        List<String> result = new ArrayList<>();
        for (int i = Math.max(0, array.length() - 2048); i < array.length(); i++) {
            String value = array.getString(i);
            if (value.length() > 2048) throw new JSONException("Invalid history length.");
            result.add(value);
        }
        return result;
    }
}
