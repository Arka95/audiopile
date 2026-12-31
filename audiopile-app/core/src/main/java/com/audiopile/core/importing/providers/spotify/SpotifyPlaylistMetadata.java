package com.audiopile.core.importing.providers.spotify;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
/**
 * Pure parser for Spotify public playlist pages, with no network access. It reads the Base64
 * encoded JSON in the {@code <script id="initialState">} element of the playlist page and the
 * {@code <script id="__NEXT_DATA__">} JSON of the embed page, and returns ordered Track entries
 * (including repeated occurrences) as a {@link ProviderPlaylist} with an explicit completeness
 * flag and expected total. Unreadable data raises an {@link ImportFailure}.
 */
public final class SpotifyPlaylistMetadata {
    private static final Pattern SCRIPT = Pattern.compile(
            "<script\\b([^>]*)>(.*?)</script\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final int MAX_TRACKS = 20_000;

    private SpotifyPlaylistMetadata() {}

    /** Select the requested playlist's public entity and adapt V2/V3 track metadata.
     * The reported total and pagination distinguish a full playlist from a public preview.
     */
    public static ProviderPlaylist parse(String url, String html) throws ImportFailure {
        String normalized = SpotifyLinks.canonical(url);
        try {
            JSONObject entities = pageEntities(html);
            // Entities are keyed by Spotify URI; the requested playlist must be present and self-identify.
            JSONObject playlist = entities.optJSONObject(SpotifyLinks.playlistUri(normalized));
            if (playlist == null) {
                throw ImportFailure.sourceUnavailable("The Spotify playlist metadata is unavailable.");
            }
            if (!SpotifyLinks.playlistUri(normalized).equals(playlist.getString("uri"))) {
                throw ImportFailure.sourceUnavailable("The Spotify playlist identity does not match.");
            }
            JSONObject content = playlist.getJSONObject("content");
            JSONArray items = content.getJSONArray("items");
            int total = content.getInt("totalCount");
            if (total < 0 || total > MAX_TRACKS || items.length() > total) {
                throw ImportFailure.sourceIncomplete("The Spotify playlist count is inconsistent.");
            }
            List<ProviderTrack> tracks = new ArrayList<>();
            for (int index = 0; index < items.length(); index++) {
                tracks.add(track(items.getJSONObject(index), index + 1));
            }
            JSONObject paging = content.optJSONObject("pagingInfo");
            // A non-null nextOffset means Spotify truncated the list, so the result is not complete.
            boolean more = paging != null && !paging.isNull("nextOffset");
            return new ProviderPlaylist(normalized, playlist.getString("name"), tracks,
                    tracks.size() == total && !more, total, coverArt(playlist));
        } catch (JSONException | IllegalArgumentException exception) {
            throw ImportFailure.sourceFormatChanged("The public Spotify playlist data could not be parsed.");
        }
    }

    /**
     * Reads the Track shown on a public {@code /track/<id>} page from the same Base64 page state as a playlist. The
     * page must contain the requested Track, otherwise it is SOURCE_UNAVAILABLE; missing fields are SOURCE_FORMAT_CHANGED.
     */
    static ProviderTrack parseAudio(String url, String html) throws ImportFailure {
        String uri = SpotifyLinks.audioUri(url);
        try {
            JSONObject track = pageEntities(html).optJSONObject(uri);
            if (track == null || !uri.equals(track.optString("uri"))) {
                throw ImportFailure.sourceUnavailable("The Spotify audio data is unavailable.");
            }
            JSONArray artists = new JSONArray(track.getJSONObject("firstArtist").getJSONArray("items").toString());
            JSONObject others = track.optJSONObject("otherArtists");
            JSONArray more = others == null ? null : others.optJSONArray("items");
            for (int index = 0; more != null && index < more.length(); index++) artists.put(more.getJSONObject(index));
            JSONObject duration = track.optJSONObject("duration");
            JSONObject album = track.optJSONObject("albumOfTrack");
            return adapt(uri, track.getString("name"), artists(artists, true),
                    album == null ? "" : album.optString("name"), 1,
                    duration == null ? -1 : seconds(duration.optLong("totalMilliseconds", -1)))
                    .withCoverArt(album == null ? "" : coverArt(album), "");
        } catch (JSONException | IllegalArgumentException exception) {
            throw ImportFailure.sourceFormatChanged("The public Spotify audio data could not be parsed.");
        }
    }

    /** Decodes the page's Base64 {@code initialState} and returns its entities, keyed by Spotify URI. */
    private static JSONObject pageEntities(String html) throws ImportFailure, JSONException {
        return new JSONObject(new String(Base64.getDecoder().decode(
                script(html, "initialState").strip()), StandardCharsets.UTF_8))
                .getJSONObject("entities").getJSONObject("items");
    }

    /** Expand a public preview using the same playlist's embed data, retaining richer tags.
     * Preserve the reported total and verify the ordered prefix even when Spotify caps the list.
     */
    public static ProviderPlaylist expandWithEmbed(ProviderPlaylist preview, String html) throws ImportFailure {
        try {
            JSONObject entity = new JSONObject(script(html, "__NEXT_DATA__")).getJSONObject("props")
                    .getJSONObject("pageProps").getJSONObject("state").getJSONObject("data").getJSONObject("entity");
            if (!"playlist".equals(entity.getString("type"))
                    || !SpotifyLinks.playlistUri(preview.url()).equals(entity.getString("uri"))) {
                throw new IllegalArgumentException("The Spotify embed belongs to a different playlist.");
            }
            JSONArray items = entity.getJSONArray("trackList");
            // The embed list must extend the preview: same order for the shared prefix, never beyond the known total.
            if (items.length() < preview.tracks().size() || items.length() > preview.expectedCount()) {
                throw ImportFailure.sourceUnavailable("The Spotify embed has an inconsistent track count.");
            }
            Map<String, ProviderTrack> metadata = new HashMap<>();
            for (ProviderTrack track : preview.tracks()) metadata.put(track.trackId(), track);
            List<ProviderTrack> tracks = new ArrayList<>();
            for (int index = 0; index < items.length(); index++) {
                JSONObject item = items.getJSONObject(index);
                if (!"track".equals(item.getString("entityType"))) {
                    throw new IllegalArgumentException("The Spotify playlist contains a non-track item.");
                }
                String uri = item.getString("uri");
                String id = SpotifyLinks.trackId(uri);
                if (index < preview.tracks().size() && !id.equals(preview.tracks().get(index).trackId())) {
                    throw new IllegalArgumentException("The Spotify playlist changed while reading it.");
                }
                ProviderTrack previous = metadata.get(id);
                tracks.add(adapt(uri, item.getString("title"), item.getString("subtitle"),
                        previous == null ? "" : previous.album(), index + 1, seconds(item.optLong("duration", -1)))
                        .withCoverArt(previous == null ? coverArt(item) : previous.coverArtUrl(), ""));
            }
            String playlistCoverArt = coverArt(entity);
            return new ProviderPlaylist(preview.source(), preview.name(), tracks,
                    tracks.size() == preview.expectedCount(), preview.expectedCount(),
                    playlistCoverArt.isBlank() ? preview.coverArtUrl() : playlistCoverArt);
        } catch (JSONException exception) {
            throw ImportFailure.sourceFormatChanged("The public Spotify embed data could not be parsed.");
        } catch (IllegalArgumentException exception) {
            throw ImportFailure.sourceUnavailable("The public Spotify embed metadata is invalid or unavailable.");
        }
    }

    /**
     * Adapts one playlist item into a {@link ProviderTrack}, accepting two page layouts.
     * The newer layout nests data under {@code itemV3.data.identityTrait} (duration in seconds);
     * the older one under {@code itemV2.data} (duration in milliseconds, possibly absent and then -1).
     * Missing mandatory fields raise {@link JSONException}.
     */
    private static ProviderTrack track(JSONObject item, int position) throws JSONException {
        JSONObject wrapper = item.optJSONObject("itemV3");
        if (wrapper != null) {
            JSONObject data = wrapper.getJSONObject("data");
            JSONObject identity = data.getJSONObject("identityTrait");
            JSONObject parent = identity.optJSONObject("contentHierarchyParent");
            JSONObject album = parent == null ? null : parent.optJSONObject("identityTrait");
            return adapt(data.getString("uri"), identity.getString("name"),
                    artists(identity.getJSONObject("contributors").getJSONArray("items"), false),
                    album == null ? "" : album.optString("name"), position,
                    data.getJSONObject("consumptionExperienceTrait").getJSONObject("duration").getLong("seconds"))
                    .withCoverArt(coverArt(album == null ? identity : album), "");
        }
        JSONObject data = item.getJSONObject("itemV2").getJSONObject("data");
        JSONObject duration = data.optJSONObject("trackDuration");
        if (duration == null) duration = data.optJSONObject("duration");
        JSONObject album = data.optJSONObject("albumOfTrack");
        return adapt(data.getString("uri"), data.getString("name"),
                artists(data.getJSONObject("artists").getJSONArray("items"), true),
                album == null ? "" : album.optString("name"), position,
                duration == null ? -1 : seconds(duration.optLong("totalMilliseconds", -1)))
                .withCoverArt(album == null ? "" : coverArt(album), "");
    }

    /** Select the smallest exposed source at least 256 pixels wide, otherwise the largest.
     * Only known cover/image containers are traversed; image retrieval still validates the payload.
     */
    private static String coverArt(JSONObject object) {
        for (String key : List.of("coverArt", "visualIdentity", "image", "images", "sources", "items")) {
            JSONObject nested = object.optJSONObject(key);
            if (nested != null) {
                String found = coverArt(nested);
                if (!found.isBlank()) return found;
            }
            JSONArray entries = object.optJSONArray(key);
            if (entries == null) continue;
            String selected = "";
            int score = Integer.MAX_VALUE;
            for (int index = 0; index < entries.length(); index++) {
                JSONObject entry = entries.optJSONObject(index);
                if (entry == null) continue;
                String url = entry.optString("url");
                if (url.isBlank()) url = coverArt(entry);
                int width = Math.max(0, entry.optInt("width", 0));
                // Lower rank wins: widths >= 256 rank by width (smallest adequate); narrower ones rank after, widest first.
                int rank = width >= 256 ? width : 1_000_000 - Math.min(width, 999_999);
                if (!url.isBlank() && rank < score) {
                    selected = url;
                    score = rank;
                }
            }
            if (!selected.isBlank()) return selected;
        }
        return "";
    }

    /**
     * Joins contributor names into a comma-separated artist string, skipping blank names.
     * With {@code profiles} true each entry keeps its name under a {@code profile} object (old
     * layout); otherwise the name is directly on the entry (new layout).
     */
    private static String artists(JSONArray entries, boolean profiles) throws JSONException {
        List<String> names = new ArrayList<>();
        for (int index = 0; index < entries.length(); index++) {
            JSONObject entry = entries.getJSONObject(index);
            if (profiles) entry = entry.getJSONObject("profile");
            String name = entry.getString("name").strip();
            if (!name.isBlank()) names.add(name);
        }
        return String.join(", ", names);
    }

    /**
     * Builds a {@link ProviderTrack} from already extracted fields after validating them.
     * Blank title or artist, or a duration below -1 (-1 means unknown), is rejected with
     * {@link IllegalArgumentException}; the id and source URL derive from the {@code spotify:track:} URI.
     */
    private static ProviderTrack adapt(String uri, String title, String artist, String album,
            int position, long duration) {
        if (title.isBlank() || artist.isBlank() || duration < -1) {
            throw new IllegalArgumentException("A Spotify track is missing metadata.");
        }
        return new ProviderTrack(SpotifyLinks.trackId(uri), title.strip(), artist.strip(), album.strip(),
                position, duration, SpotifyLinks.trackUrl(uri));
    }

    /**
     * Converts milliseconds to whole seconds, truncating, and keeps negative (unknown) as -1.
     */
    private static long seconds(long millis) {
        return millis < 0 ? -1 : millis / 1000;
    }

    /**
     * Returns the body of the {@code <script>} element whose {@code id} attribute equals the given id.
     * Scans all script tags with a case-insensitive regex; fails with a source-unavailable
     * {@link ImportFailure} when no such element exists.
     */
    private static String script(String html, String id) throws ImportFailure {
        Pattern attribute = Pattern.compile("\\bid\\s*=\\s*(['\"])" + Pattern.quote(id) + "\\1",
                Pattern.CASE_INSENSITIVE);
        Matcher scripts = SCRIPT.matcher(html);
        while (scripts.find()) {
            if (attribute.matcher(scripts.group(1)).find()) return scripts.group(2);
        }
        throw ImportFailure.sourceUnavailable("The public Spotify page has no playlist metadata.");
    }
}
