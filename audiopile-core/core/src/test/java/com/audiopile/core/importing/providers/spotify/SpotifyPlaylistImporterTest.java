package com.audiopile.core.importing.providers.spotify;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;
/** Synthetic public Spotify metadata exercises extraction without network, media or credentials. */
public class SpotifyPlaylistImporterTest {
    static final String ID = "37i9dQZF1DWXRqgorJj26U";
    public static final String URL = "https://open.spotify.com/playlist/" + ID;
    public static final String FIRST = "0ofHAoxe9vBkTCp2UQIavz";
    private static final String SECOND = "0ofHAoxe9vBkTCp2UQIaVz";

    @Test public void adaptsCompleteV2MetadataAndRetainsRepeatedOccurrences() throws Exception {
        List<String> reads = new ArrayList<>();
        SpotifyPlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) -> {
            reads.add(url);
            return page(2, item(FIRST), item(FIRST));
        });
        ProviderPlaylist result = importer.importPlaylist(new PlaylistLink(
                "https://open.spotify.com/intl-de/playlist/" + ID + "?si=share#fragment"), () -> {});
        assertEquals(List.of(URL), reads);
        assertEquals(URL, result.url());
        assertEquals("Synthetic rock", result.name());
        assertTrue(result.countVerified());
        assertEquals(2, result.expectedCount());
        ProviderTrack track = result.tracks().get(0);
        assertEquals("Artist One, Artist Two", track.artist());
        assertEquals("Album", track.album());
        assertEquals(185, track.durationSeconds());
        assertEquals("https://open.spotify.com/track/" + FIRST, track.trackUrl());
        assertTrue(track.trackId().startsWith("spotify:"));
        assertEquals(track.identity(), result.tracks().get(1).identity());
        assertEquals(2, result.tracks().get(1).position());
    }

    @Test public void anAudioLinkReadsItsOwnPageAndGetsTheSameIdAsInAPlaylist() throws Exception {
        String url = "https://open.spotify.com/track/" + FIRST;
        JSONObject artist = new JSONObject("{\"items\":[{\"profile\":{\"name\":\"Artist One\"}}]}");
        JSONObject others = new JSONObject("{\"items\":[{\"profile\":{\"name\":\"Artist Two\"}}]}");
        JSONObject audio = new JSONObject().put("uri", "spotify:track:" + FIRST).put("name", "First")
                .put("firstArtist", artist).put("otherArtists", others)
                .put("albumOfTrack", new JSONObject().put("name", "Album"))
                .put("duration", new JSONObject().put("totalMilliseconds", 185_900));
        String html = "<script id='initialState' type='text/plain'>" + Base64.getEncoder().encodeToString(
                new JSONObject().put("entities", new JSONObject().put("items",
                        new JSONObject().put("spotify:track:" + FIRST, audio))).toString()
                        .getBytes(StandardCharsets.UTF_8)) + "</script>";
        SpotifyPlaylistImporter importer = importer(html, "");
        ProviderTrack track = importer.importAudio(importer.classify(url + "?si=share"), () -> {});
        ProviderTrack listed = importer(page(1, item(FIRST)), "")
                .importPlaylist(new PlaylistLink(URL), () -> {}).tracks().get(0);
        assertEquals(listed.trackId(), track.trackId());
        assertEquals(url, track.trackUrl());
        assertEquals("Artist One, Artist Two", track.artist());
        assertEquals("Album", track.album());
        assertEquals(185, track.durationSeconds());
        assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE, assertThrows(ImportFailure.class, () -> importer
                .importAudio(importer.classify("https://open.spotify.com/track/" + SECOND), () -> {})).code());
        assertEquals(url, SpotifyLinks.redirect(url, url + "?go=1"));
        assertThrows(ImportFailure.class,
                () -> SpotifyLinks.redirect(url, "https://open.spotify.com/track/" + SECOND));
    }

    @Test public void adaptsV3TraitsAndConfirmedEmptyPlaylists() throws Exception {
        JSONObject identity = new JSONObject().put("name", "First")
                .put("contributors", new JSONObject().put("items",
                        new JSONArray().put(new JSONObject().put("name", "Artist"))))
                .put("contentHierarchyParent", new JSONObject().put("identityTrait",
                        new JSONObject().put("name", "Album")));
        JSONObject row = new JSONObject().put("itemV3", new JSONObject().put("data",
                new JSONObject().put("uri", "spotify:track:" + FIRST).put("identityTrait", identity)
                        .put("consumptionExperienceTrait", new JSONObject()
                                .put("duration", new JSONObject().put("seconds", 186)))));
        ProviderPlaylist result = importer(page(1, row), "").importPlaylist(new PlaylistLink(URL), () -> {});
        assertEquals("Artist", result.tracks().get(0).artist());
        assertEquals("Album", result.tracks().get(0).album());
        assertEquals(186, result.tracks().get(0).durationSeconds());
        ProviderPlaylist empty = importer(page(0), "").importPlaylist(new PlaylistLink(URL), () -> {});
        assertTrue(empty.countVerified());
        assertTrue(empty.tracks().isEmpty());
    }

    @Test public void completesPreviewFromEmbedWithoutMergingCaseSensitiveTrackIds() throws Exception {
        ProviderPlaylist result = importer(page(3, item(FIRST)),
                embed(ID, entry(FIRST), entry(SECOND), entry(FIRST)))
                .importPlaylist(new PlaylistLink(URL), () -> {});
        assertTrue(result.countVerified());
        assertEquals(3, result.tracks().size());
        assertEquals("Album", result.tracks().get(0).album());
        assertEquals("", result.tracks().get(1).album());
        assertEquals("Album", result.tracks().get(2).album());
        assertNotEquals(result.tracks().get(0).identity(), result.tracks().get(1).identity());
        assertFalse(result.tracks().get(0).matches(result.tracks().get(1)));
        assertEquals(3, result.tracks().get(2).position());
    }

    @Test public void importsHundredExposedSongsAndRetainsTwoHundredTrackTotal() throws Exception {
        JSONObject[] exposed = new JSONObject[100];
        for (int index = 0; index < exposed.length; index++) exposed[index] = entry(FIRST);
        ProviderPlaylist result = importer(page(200, item(FIRST)), embed(ID, exposed))
                .importPlaylist(new PlaylistLink(URL), () -> {});
        assertEquals(100, result.tracks().size());
        assertEquals(200, result.expectedCount());
        assertFalse(result.countVerified());
    }

    @Test public void invalidEmbedsPreserveTheAlreadyValidatedPublicPreview() throws Exception {
        String preview = page(2, item(FIRST));
        for (String invalid : List.of(
                embed("47i9dQZF1DWXRqgorJj26U", entry(FIRST), entry(SECOND)),
                embed(ID, entry(SECOND), entry(FIRST)),
                embed(ID, entry(FIRST), entry(SECOND).put("entityType", "episode")))) {
            ProviderPlaylist result = importer(preview, invalid).importPlaylist(new PlaylistLink(URL), () -> {});
            assertEquals(1, result.tracks().size());
            assertEquals(2, result.expectedCount());
            assertFalse(result.countVerified());
        }
    }

    @Test public void rejectsMissingAttributionAndMalformedPrimaryMetadata() throws Exception {
        JSONObject missing = item(FIRST);
        missing.getJSONObject("itemV2").getJSONObject("data").put("artists",
                new JSONObject().put("items", new JSONArray()));
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> importer(page(1, missing), "").importPlaylist(new PlaylistLink(URL), () -> {})).code());
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> importer("<script id='initialState'>invalid!</script>", "")
                        .importPlaylist(new PlaylistLink(URL), () -> {})).code());
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> importer(page(1, new JSONObject().put("itemV4", new JSONObject())), "")
                        .importPlaylist(new PlaylistLink(URL), () -> {})).code());
        assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE, assertThrows(ImportFailure.class,
                () -> importer("<html>Sign in</html>", "").importPlaylist(new PlaylistLink(URL), () -> {})).code());
    }

    @Test public void malformedEmbedSchemaFailsInsteadOfSilentlyUsingThePreview() throws Exception {
        SpotifyPlaylistImporter importer = importer(page(2, item(FIRST)),
                "<script id='__NEXT_DATA__'>{\"props\":{}}</script>");
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> importer.importPlaylist(new PlaylistLink(URL), () -> {})).code());
    }

    @Test public void unavailableEmbedKeepsPublicTracksButCancellationStillPropagates() throws Exception {
        SpotifyPlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) -> {
            if (url.contains("/embed/")) throw new java.io.IOException("Unavailable");
            return page(200, item(FIRST));
        });
        ProviderPlaylist result = importer.importPlaylist(new PlaylistLink(URL), () -> {});
        assertEquals(1, result.tracks().size());
        assertEquals(200, result.expectedCount());
        assertFalse(result.countVerified());
        SpotifyPlaylistImporter cancelled = new SpotifyPlaylistImporter((url, stop) -> {
            if (url.contains("/embed/")) throw new InterruptedException();
            return page(200, item(FIRST));
        });
        assertThrows(InterruptedException.class, () -> cancelled.importPlaylist(new PlaylistLink(URL), () -> {}));
    }

    @Test public void cancellationStopsBeforeFetchingTheNextDocument() {
        AtomicBoolean cancelled = new AtomicBoolean();
        AtomicInteger reads = new AtomicInteger();
        SpotifyPlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) -> {
            reads.incrementAndGet();
            cancelled.set(true);
            return page(2, item(FIRST));
        });
        assertThrows(InterruptedException.class, () -> importer.importPlaylist(new PlaylistLink(URL), () -> {
            if (cancelled.get()) throw new InterruptedException();
        }));
        assertEquals(1, reads.get());
        assertThrows(InterruptedException.class, () -> importer.importPlaylist(new PlaylistLink(URL), () -> {
            throw new InterruptedException();
        }));
        assertEquals(1, reads.get());
    }

    @Test public void validatesResourcePathsAndSamePlaylistRedirectsWithoutFetching() {
        SpotifyPlaylistImporter importer = new SpotifyPlaylistImporter((url, stop) -> {
            fail("Invalid URLs must not reach transport.");
            return "";
        });
        for (String invalid : List.of("http://open.spotify.com/playlist/" + ID,
                "https://open.spotify.com.evil.example/playlist/" + ID,
                "https://user@open.spotify.com/playlist/" + ID,
                "https://open.spotify.com:443/playlist/" + ID,
                "https://open.spotify.com/track/" + FIRST)) {
            assertThrows(IllegalArgumentException.class,
                    () -> importer.importPlaylist(new PlaylistLink(invalid), () -> {}));
        }
        assertThrows(IllegalArgumentException.class,
                () -> SpotifyLinks.redirect(URL, "https://example.com/playlist/" + ID));
        assertThrows(ImportFailure.class,
                () -> SpotifyLinks.redirect(URL, URL.replace("37i", "37I")));
        assertEquals(URL, SpotifyLinks.canonical(SpotifyLinks.embed(URL)));
    }

    @Test public void retainsAlbumCoverArtAndCarriesPlaylistFallbackThroughEmbedExpansion() throws Exception {
        JSONObject first = item(FIRST);
        first.getJSONObject("itemV2").getJSONObject("data").getJSONObject("albumOfTrack")
                .put("coverArt", new JSONObject().put("sources", new JSONArray()
                        .put(new JSONObject().put("url", "https://images.example/track.jpg").put("width", 300))));
        JSONObject entity = new JSONObject().put("type", "playlist").put("uri", "spotify:playlist:" + ID)
                .put("trackList", new JSONArray().put(entry(FIRST)).put(entry(SECOND)))
                .put("coverArt", new JSONObject().put("sources", new JSONArray()
                        .put(new JSONObject().put("url", "https://images.example/playlist.jpg").put("width", 300))));
        ProviderPlaylist result = importer(page(2, first), entityEmbed(entity))
                .importPlaylist(new PlaylistLink(URL), () -> {});
        assertEquals("https://images.example/track.jpg", result.tracks().get(0).coverArtUrl());
        assertEquals("", result.tracks().get(1).coverArtUrl());
        assertEquals("https://images.example/playlist.jpg", result.tracks().get(1).playlistCoverArtUrl());
    }

    private static SpotifyPlaylistImporter importer(String page, String embed) {
        return new SpotifyPlaylistImporter((url, stop) -> url.contains("/embed/") ? embed : page);
    }

    public static JSONObject item(String id) throws Exception {
        JSONArray artists = new JSONArray()
                .put(new JSONObject().put("profile", new JSONObject().put("name", "Artist One")))
                .put(new JSONObject().put("profile", new JSONObject().put("name", "Artist Two")));
        return new JSONObject().put("itemV2", new JSONObject().put("data", new JSONObject()
                .put("uri", "spotify:track:" + id).put("name", "First")
                .put("artists", new JSONObject().put("items", artists))
                .put("albumOfTrack", new JSONObject().put("name", "Album"))
                .put("trackDuration", new JSONObject().put("totalMilliseconds", 185_900))));
    }

    public static String page(int total, JSONObject... items) throws Exception {
        JSONObject playlist = new JSONObject().put("uri", "spotify:playlist:" + ID).put("name", "Synthetic rock")
                .put("content", new JSONObject().put("items", new JSONArray(items)).put("totalCount", total)
                        .put("pagingInfo", new JSONObject().put("nextOffset",
                                total > items.length ? items.length : JSONObject.NULL)));
        JSONObject state = new JSONObject().put("entities", new JSONObject().put("items",
                new JSONObject().put("spotify:playlist:" + ID, playlist)));
        return "<script id='initialState' type='text/plain'>" + Base64.getEncoder()
                .encodeToString(state.toString().getBytes(StandardCharsets.UTF_8)) + "</script>";
    }

    private static JSONObject entry(String id) throws Exception {
        return new JSONObject().put("uri", "spotify:track:" + id).put("title", "First")
                .put("subtitle", "Artist One, Artist Two").put("entityType", "track").put("duration", 185_900);
    }

    private static String embed(String id, JSONObject... items) throws Exception {
        JSONObject entity = new JSONObject().put("type", "playlist").put("uri", "spotify:playlist:" + id)
                .put("trackList", new JSONArray(items));
        return entityEmbed(entity);
    }

    private static String entityEmbed(JSONObject entity) throws Exception {
        JSONObject state = new JSONObject().put("props", new JSONObject().put("pageProps", new JSONObject()
                .put("state", new JSONObject().put("data", new JSONObject().put("entity", entity)))));
        return "<script id='__NEXT_DATA__' type='application/json'>" + state + "</script>";
    }
}
