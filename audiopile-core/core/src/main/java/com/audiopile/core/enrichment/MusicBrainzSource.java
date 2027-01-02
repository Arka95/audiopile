package com.audiopile.core.enrichment;

import com.audiopile.core.enrichment.SourceUnavailableException.Reason;
import com.audiopile.core.interfaces.ICancellation;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Searches MusicBrainz and names covers in the Cover Art Archive.
 *
 * <p>MusicBrainz allows about one request per second, so requests are spaced out. It shares one allowance among everyone,
 * refills it every second and turns requests away once it is used up, so a busy answer is asked again about a second
 * later. Connections stay open between requests, which makes a repeat cheap. Albums already read are remembered. One
 * instance serves one run on one thread.
 */
final class MusicBrainzSource implements IMetadataSource {
    /** Opens a connection to an address; tests supply canned answers. */
    interface IConnections { HttpURLConnection open(String url) throws IOException; }
    /** Waits for the given time; tests record the wait. */
    interface IPause { void sleep(long millis) throws InterruptedException; }

    private static final String SERVICE = "https://musicbrainz.org/ws/2/";
    private static final String USER_AGENT = "Audiopile/0.1.0";
    private static final int MAX_ANSWER = 8 * 1024 * 1024;
    private static final int LOST_CONNECTIONS = 3;
    /** Most requests are turned away under load, whatever the song, so a busy answer is worth repeating often. */
    private static final int BUSY_ANSWERS = 20;
    private static final long INTERVAL = 1_100;
    private static final long BUSY_WAIT = 1_000;
    private static final long MAX_WAIT = 30_000;

    private final IConnections connections;
    private final IPause pause;
    private final LongSupplier clock;
    private final ICancellation cancellation;
    private final Map<String, Album> albums = new HashMap<>();
    private long nextRequest;

    /** Uses the network and the system clock; waits end early when {@code cancellation} asks for it. */
    MusicBrainzSource(ICancellation cancellation) {
        this(url -> (HttpURLConnection) URI.create(url).toURL().openConnection(), millis -> {
            for (long left = millis; left > 0; left -= 200) {
                cancellation.check();
                Thread.sleep(Math.min(left, 200));
            }
        }, () -> System.nanoTime() / 1_000_000, cancellation);
    }

    /** Test seam: supplies the connections, the waiting and the clock in milliseconds. */
    MusicBrainzSource(IConnections connections, IPause pause, LongSupplier clock, ICancellation cancellation) {
        this.connections = connections;
        this.pause = pause;
        this.clock = clock;
        this.cancellation = cancellation;
        this.nextRequest = clock.getAsLong();
    }

    /** Asks for recordings whose title and artist contain the given words, best match first. */
    @Override public List<Recording> recordings(String title, List<String> artists)
            throws SourceUnavailableException, InterruptedException {
        String query = "recording:" + quoted(title) + " AND artist:("
                + artists.stream().map(MusicBrainzSource::quoted).collect(Collectors.joining(" OR ")) + ")";
        String answer = get("recording?fmt=json&limit=50&query=" + encoded(query));
        List<Recording> found = new ArrayList<>();
        try {
            for (JSONObject recording : objects(new JSONObject(answer), "recordings")) {
                String artist = credit(recording);
                List<Release> releases = new ArrayList<>();
                for (JSONObject release : objects(recording, "releases")) releases.add(release(release, artist));
                found.add(new Recording(text(recording, "title"), text(recording, "disambiguation"),
                        recording.optLong("length", 0), names(recording), releases));
            }
        } catch (JSONException unreadable) {
            throw new SourceUnavailableException(Reason.UNREADABLE, unreadable);
        }
        return found;
    }

    /** Reads the album's credited artist and genres, once per album in a run. */
    @Override public Album album(String groupId) throws SourceUnavailableException, InterruptedException {
        Album known = albums.get(groupId);
        if (known != null) return known;
        String answer = get("release-group/" + encoded(groupId)
                + "?fmt=json&inc=genres+artist-credits");
        try {
            JSONObject group = new JSONObject(answer);
            Map<String, Integer> artistGenres = new HashMap<>();
            for (JSONObject credit : objects(group, "artist-credit")) {
                JSONObject artist = credit.optJSONObject("artist");
                if (artist != null) genres(artist).forEach((name, votes) -> artistGenres.merge(name, votes, Integer::sum));
            }
            Album album = new Album(credit(group), genres(group), artistGenres);
            albums.put(groupId, album);
            return album;
        } catch (JSONException unreadable) {
            throw new SourceUnavailableException(Reason.UNREADABLE, unreadable);
        }
    }

    /** Names the 500-pixel front cover chosen for the album. */
    @Override public String coverArtUrl(String groupId) {
        return "https://coverartarchive.org/release-group/" + groupId + "/front-500";
    }

    /**
     * Reads one answer, repeating a request that failed on the way or found the service busy. The wait after a busy
     * answer does not grow: answering takes a moment too, so each repeat falls in a different part of the second and
     * soon meets the refilled allowance. An address the service does not know reads as an empty JSON object.
     */
    private String get(String path) throws SourceUnavailableException, InterruptedException {
        int busy = 0;
        int lost = 0;
        while (true) {
            cancellation.check();
            long wait = nextRequest - clock.getAsLong();
            if (wait > 0) pause.sleep(wait);
            nextRequest = clock.getAsLong() + INTERVAL;
            HttpURLConnection connection = null;
            try {
                connection = connections.open(SERVICE + path);
                connection.setConnectTimeout(10_000);
                connection.setReadTimeout(15_000);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                connection.setRequestProperty("Accept", "application/json");
                int status = connection.getResponseCode();
                if (status == 200) return read(connection);
                finish(connection);
                if (status == 400 || status == 404) return "{}";
                if (status == 401 || status == 403) throw new SourceUnavailableException(Reason.REFUSED, null);
                if (status != 429 && status < 500) throw new SourceUnavailableException(Reason.UNREADABLE, null);
                if (++busy == BUSY_ANSWERS) throw new SourceUnavailableException(Reason.BUSY, null);
                nextRequest = Math.max(nextRequest,
                        clock.getAsLong() + busyWait(connection.getHeaderField("Retry-After")));
            } catch (IOException unreachable) {
                if (connection != null) connection.disconnect();
                cancellation.check();
                if (++lost == LOST_CONNECTIONS) throw new SourceUnavailableException(Reason.OFFLINE, unreachable);
            }
        }
    }

    /** Reads an error answer to its end, which lets the next request use the same connection. */
    private static void finish(HttpURLConnection connection) throws IOException {
        try (InputStream rest = connection.getErrorStream()) {
            byte[] buffer = new byte[1_024];
            while (rest != null && rest.read(buffer) >= 0) { }
        }
    }

    /** Returns how long to wait after a busy answer: the seconds it names, within limits, or one second. */
    private static long busyWait(String seconds) {
        try {
            return Math.max(BUSY_WAIT, Math.min(MAX_WAIT, Long.parseLong(seconds.strip()) * 1_000));
        } catch (NumberFormatException | NullPointerException unnamed) {
            return BUSY_WAIT;
        }
    }

    /** Reads the whole body as UTF-8, refusing one above the size limit. */
    private static String read(HttpURLConnection connection) throws IOException {
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            byte[] buffer = new byte[16_384];
            for (int bytes; (bytes = input.read(buffer)) >= 0;) {
                if (body.size() + bytes > MAX_ANSWER) throw new IOException("The answer is too large.");
                body.write(buffer, 0, bytes);
            }
            return body.toString(StandardCharsets.UTF_8.name());
        }
    }

    /** Reads one release; its artist is left out of the answer when it is the recording's artist. */
    private static Release release(JSONObject release, String recordingArtist) {
        JSONObject group = release.optJSONObject("release-group");
        if (group == null) group = new JSONObject();
        List<String> types = new ArrayList<>();
        JSONArray secondary = group.optJSONArray("secondary-types");
        for (int index = 0; secondary != null && index < secondary.length(); index++) types.add(secondary.optString(index));
        String artist = credit(release);
        return new Release(text(release, "title"), text(release, "status"), text(release, "date"),
                artist.isBlank() ? recordingArtist : artist, text(group, "id"), text(group, "primary-type"), types);
    }

    /** Joins the credited names with the words between them, as printed on the release. */
    private static String credit(JSONObject credited) {
        StringBuilder names = new StringBuilder();
        for (JSONObject credit : objects(credited, "artist-credit")) {
            names.append(text(credit, "name")).append(text(credit, "joinphrase"));
        }
        return names.toString().strip();
    }

    /** Lists each credited artist by the credited name and by the artist's own name. */
    private static List<String> names(JSONObject credited) {
        List<String> names = new ArrayList<>();
        for (JSONObject credit : objects(credited, "artist-credit")) {
            names.add(text(credit, "name"));
            JSONObject artist = credit.optJSONObject("artist");
            if (artist != null) names.add(text(artist, "name"));
        }
        return names;
    }

    /** Reads the genre names with their vote counts. */
    private static Map<String, Integer> genres(JSONObject item) {
        Map<String, Integer> genres = new HashMap<>();
        for (JSONObject genre : objects(item, "genres")) genres.put(text(genre, "name"), genre.optInt("count"));
        genres.remove("");
        return genres;
    }

    /** Returns the objects of an array, or none when the array is absent. */
    private static List<JSONObject> objects(JSONObject parent, String name) {
        List<JSONObject> objects = new ArrayList<>();
        JSONArray array = parent.optJSONArray(name);
        for (int index = 0; array != null && index < array.length(); index++) {
            JSONObject object = array.optJSONObject(index);
            if (object != null) objects.add(object);
        }
        return objects;
    }

    /** Returns a text value, or empty text when it is absent or null. */
    private static String text(JSONObject parent, String name) {
        return parent.isNull(name) ? "" : parent.optString(name);
    }

    /** Escapes text for an address. */
    private static String encoded(String text) {
        try {
            return URLEncoder.encode(text, StandardCharsets.UTF_8.name());
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Quotes words for the search syntax. */
    private static String quoted(String words) {
        return '"' + words.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }
}
