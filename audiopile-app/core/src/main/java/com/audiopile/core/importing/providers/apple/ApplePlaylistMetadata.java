package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
/** Pure adapter from Apple public server-rendered playlist data to Audiopile's portable metadata. */
public final class ApplePlaylistMetadata {
    private static final Pattern SCRIPT = Pattern.compile(
            "<script\\b([^>]*)>(.*?)</script\\s*>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern DATA_ID = Pattern.compile(
            "\\bid\\s*=\\s*(['\"])serialized-server-data\\1", Pattern.CASE_INSENSITIVE);
    private static final int MAX_TRACKS = 20_000;

    private ApplePlaylistMetadata() {}

    /** Select only the requested playlist's header and track section, ignoring recommendations.
     * Preserve occurrence order and reject truncated/invalid lists before scheduling downloads.
     */
    public static ProviderPlaylist parse(String url, String html) throws ImportFailure {
        String normalized = AppleMusicLinks.canonical(url);
        String playlistId = AppleMusicLinks.playlistId(normalized);
        boolean foundHeader = false;
        try {
            JSONArray pages = new JSONObject(serverData(html)).getJSONArray("data");
            for (int page = 0; page < pages.length(); page++) {
                JSONObject data = pages.getJSONObject(page).optJSONObject("data");
                if (data == null) continue;
                JSONArray sections = data.optJSONArray("sections");
                if (sections == null) continue;
                JSONObject header = null;
                JSONArray items = null;
                for (int index = 0; index < sections.length(); index++) {
                    JSONObject section = sections.getJSONObject(index);
                    JSONArray entries = section.optJSONArray("items");
                    if (entries == null) continue;
                    if ("containerDetailHeaderLockup".equals(section.optString("itemKind"))
                            && entries.length() > 0 && playlistId.equals(identifier(
                                    entries.getJSONObject(0).optJSONObject("contentDescriptor")))) {
                        header = entries.getJSONObject(0);
                    }
                    if ("trackLockup".equals(section.optString("itemKind"))
                            && playlistId.equals(identifier(section.optJSONObject("containerContentDescriptor")))) {
                        if (items != null) throw ImportFailure.sourceUnavailable("Ambiguous playlist sections.");
                        items = entries;
                    }
                }
                if (header != null) {
                    foundHeader = true;
                    if (items != null) return adapt(normalized, header, items);
                    if (header.optInt("trackCount", -1) == 0) return adapt(normalized, header, new JSONArray());
                }
            }
        } catch (JSONException | IllegalArgumentException exception) {
            throw ImportFailure.sourceFormatChanged("The public Apple Music playlist data could not be parsed.");
        }
        if (foundHeader) throw ImportFailure.sourceFormatChanged("The Apple Music playlist track data is missing.");
        throw ImportFailure.sourceUnavailable("The public Apple Music playlist metadata is unavailable.");
    }

    private static ProviderPlaylist adapt(String url, JSONObject header, JSONArray items)
            throws JSONException, ImportFailure {
        String name = header.optString("title").strip();
        int expected = header.optInt("trackCount", -1);
        if (name.isBlank()) {
            throw ImportFailure.sourceFormatChanged("The Apple Music playlist title is missing.");
        }
        if (items.length() > MAX_TRACKS || (expected >= 0 && expected != items.length())) {
            throw ImportFailure.sourceIncomplete("The public playlist metadata is incomplete.");
        }
        List<ProviderTrack> tracks = new ArrayList<>();
        for (int index = 0; index < items.length(); index++) {
            JSONObject item = items.getJSONObject(index);
            JSONObject descriptor = item.getJSONObject("contentDescriptor");
            String id = identifier(descriptor);
            String title = item.optString("title").strip();
            String artist = item.optString("artistName").strip();
            if (artist.isBlank()) artist = linkTitles(item.optJSONArray("subtitleLinks"));
            String album = linkTitles(item.optJSONArray("tertiaryLinks"));
            URI track = URI.create(descriptor.getString("url"));
            if (!id.matches("\\d+") || title.isBlank() || artist.isBlank()
                    || !"https".equalsIgnoreCase(track.getScheme())
                    || !"music.apple.com".equalsIgnoreCase(track.getHost())
                    || track.getRawUserInfo() != null || track.getPort() != -1
                    || !"song".equals(descriptor.optString("kind"))) {
                throw ImportFailure.sourceFormatChanged("A public playlist track could not be parsed.");
            }
            long millis = item.optLong("duration", -1);
            tracks.add(new ProviderTrack("apple:" + id, title, artist, album, index + 1,
                    millis < 0 ? -1 : millis / 1000, track.toASCIIString(), coverArt(item), ""));
        }
        return new ProviderPlaylist(url, name, tracks, expected >= 0, expected, coverArt(header));
    }

    /** Request mobile-sized JPEGs from Apple's public cover art template.
     * Missing optional image metadata leaves the playlist cover available as fallback.
     */
    private static String coverArt(JSONObject item) {
        JSONObject coverArt = item.optJSONObject("artwork");
        JSONObject dictionary = coverArt == null ? null : coverArt.optJSONObject("dictionary");
        return dictionary == null ? "" : dictionary.optString("url")
                .replace("{w}", "256").replace("{h}", "256").replace("{f}", "jpg");
    }

    private static String identifier(JSONObject descriptor) {
        JSONObject ids = descriptor == null ? null : descriptor.optJSONObject("identifiers");
        return ids == null ? "" : ids.optString("storeAdamID");
    }

    private static String linkTitles(JSONArray links) throws JSONException {
        List<String> titles = new ArrayList<>();
        if (links != null) {
            for (int index = 0; index < links.length(); index++) {
                String title = links.getJSONObject(index).optString("title").strip();
                if (!title.isBlank()) titles.add(title);
            }
        }
        return String.join(", ", titles);
    }

    private static String serverData(String html) throws ImportFailure {
        Matcher scripts = SCRIPT.matcher(html);
        while (scripts.find()) {
            if (DATA_ID.matcher(scripts.group(1)).find()) return scripts.group(2);
        }
        throw ImportFailure.sourceUnavailable("The public playlist has no server-rendered track data.");
    }
}
