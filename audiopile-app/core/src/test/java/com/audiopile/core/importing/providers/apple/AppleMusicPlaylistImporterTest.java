package com.audiopile.core.importing.providers.apple;

import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.PlaylistImporterRegistry;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.importing.providers.amazon.AmazonLinks;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;
/** Offline provider adaptation tests use synthetic public-page shapes without media or network. */
public class AppleMusicPlaylistImporterTest {
    private static final String ID = "pl.u-Example123";
    private static final String URL = "https://music.apple.com/us/playlist/example/" + ID;

    @Test public void adaptsMetadataAndKeepsRepeatedOccurrencesInOrder() throws Exception {
        ProviderPlaylist result = source(page(2, item("123", "First"), item("123", "First")))
                .importPlaylist(new PlaylistLink(URL + "?l=en-US#share"), () -> {});
        assertEquals(URL, result.url());
        assertEquals("Example & Friends", result.name());
        assertTrue(result.countVerified());
        assertEquals(2, result.expectedCount());
        assertEquals(2, result.tracks().size());
        ProviderTrack first = result.tracks().get(0);
        assertEquals("apple:123", first.trackId());
        assertEquals("Artist", first.artist());
        assertEquals("Album", first.album());
        assertEquals(185, first.durationSeconds());
        assertEquals(1, first.position());
        assertEquals(2, result.tracks().get(1).position());
        assertEquals(first.identity(), result.tracks().get(1).identity());
        assertFalse(first.matches(new ProviderTrack("123", "First", "Artist", "Album", 1, 185, "")));
    }

    @Test public void anAudioLinkIsLookedUpByIdAndGetsTheSameIdAsInAPlaylist() throws Exception {
        List<String> reads = new java.util.ArrayList<>();
        String song = "{\"results\":[{\"kind\":\"song\",\"trackId\":123,\"trackName\":\"First\","
                + "\"artistName\":\"Artist\",\"collectionName\":\"Album\",\"trackTimeMillis\":185900,"
                + "\"primaryGenreName\":\"Rock\","
                + "\"artworkUrl100\":\"https://images.example/100x100bb.jpg\"}]}";
        AppleMusicPlaylistImporter importer = new AppleMusicPlaylistImporter((url, stop) -> {
            reads.add(url);
            return song;
        });
        ProviderTrack track = importer.importAudio(
                importer.classify("https://music.apple.com/in/album/name/99?i=123"), () -> {});
        assertEquals(List.of("https://itunes.apple.com/lookup?id=123&country=in"), reads);
        assertEquals("apple:123", track.trackId());
        assertEquals("https://music.apple.com/in/song/123", track.trackUrl());
        assertEquals("First", track.title());
        assertEquals("Artist", track.artist());
        assertEquals("Album", track.album());
        assertEquals(185, track.durationSeconds());
        assertEquals("https://images.example/256x256bb.jpg", track.coverArtUrl());
        assertEquals("Artist", track.albumArtist());
        assertEquals("Rock", track.genre());
    }

    @Test public void aPlaylistGetsGenresFromTheLookupAndKeepsItsTracksWhenALaterLookupFails() throws Exception {
        Object[] items = new Object[151];
        for (int index = 0; index < items.length; index++) items[index] = item("" + (1000 + index), "Song " + index);
        String page = page(items.length, items);
        List<String> lookups = new java.util.ArrayList<>();
        ProviderPlaylist result = new AppleMusicPlaylistImporter((url, stop) -> {
            if (url.equals(URL)) return page;
            lookups.add(url);
            if (lookups.size() > 1) throw new java.io.IOException("offline");
            return "{\"results\":[{\"kind\":\"song\",\"trackId\":1001,\"artistName\":\"Artist\","
                    + "\"collectionArtistName\":\"Various Artists\",\"primaryGenreName\":\"Rock\"}]}";
        }).importPlaylist(new PlaylistLink(URL), () -> {});

        assertTrue(lookups.get(0).startsWith("https://itunes.apple.com/lookup?id=1000,1001,"));
        assertEquals("https://itunes.apple.com/lookup?id=1150&country=us", lookups.get(1));
        assertEquals(151, result.tracks().size());
        assertEquals("", result.tracks().get(0).genre());
        assertEquals("Various Artists", result.tracks().get(1).albumArtist());
        assertEquals("Rock", result.tracks().get(1).genre());
        assertEquals("Album", result.tracks().get(1).album());
        assertEquals("Song 150", result.tracks().get(150).title());
    }

    @Test public void anAudioLookupRejectsOtherKindsEmptyAnswersAndRedirects() {
        String url = "https://music.apple.com/in/song/123";
        for (String missing : List.of("{\"results\":[]}",
                "{\"results\":[{\"kind\":\"music-video\",\"trackId\":123}]}")) {
            assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE, assertThrows(ImportFailure.class,
                    () -> AppleAudioMetadata.parse(url, missing)).code());
        }
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> AppleAudioMetadata.parse(url, "<html>")).code());
        String lookup = AppleMusicLinks.lookup(url);
        assertThrows(ImportFailure.class, () -> AppleMusicLinks.redirect(lookup, "https://example.com/lookup"));
    }

    @Test public void ignoresRecommendedPlaylistsAndUsesArtistLinksWhenNecessary() throws Exception {
        JSONObject track = item("124", "Second").put("artistName", JSONObject.NULL)
                .put("subtitleLinks", new JSONArray().put(new JSONObject().put("title", "One"))
                        .put(new JSONObject().put("title", "Two")));
        ProviderPlaylist result = source(page(1, track)).importPlaylist(new PlaylistLink(URL), () -> {});
        assertEquals(1, result.tracks().size());
        assertEquals("One, Two", result.tracks().get(0).artist());
    }

    @Test public void rejectsTruncatedPagesInsteadOfStartingPartialImports() throws Exception {
        ImportFailure failure = assertThrows(ImportFailure.class,
                () -> source(page(2, item("123", "First"))).importPlaylist(new PlaylistLink(URL), () -> {}));
        assertEquals(ImportFailure.Code.SOURCE_INCOMPLETE, failure.code());
    }

    @Test public void resolvesTrackCoverArtTo256PixelJpegs() throws Exception {
        JSONObject track = item("123", "First").put("artwork", new JSONObject().put("dictionary",
                new JSONObject().put("url", "https://images.example/album/{w}x{h}.{f}")));
        ProviderPlaylist result = source(page(1, track)).importPlaylist(new PlaylistLink(URL), () -> {});
        assertEquals("https://images.example/album/256x256.jpg", result.tracks().get(0).coverArtUrl());
    }

    @Test public void rejectsMissingAttributionAndMalformedPublicPages() throws Exception {
        JSONObject missing = item("123", "First");
        missing.remove("title");
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> source(page(1, missing)).importPlaylist(new PlaylistLink(URL), () -> {})).code());
        assertEquals(ImportFailure.Code.SOURCE_UNAVAILABLE, assertThrows(ImportFailure.class,
                () -> source("<html>Sign in</html>").importPlaylist(new PlaylistLink(URL), () -> {})).code());
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class, () -> source(
                "<script id='serialized-server-data'>not JSON</script>").importPlaylist(new PlaylistLink(URL), () -> {})).code());
    }

    @Test public void missingTrackSectionIsDistinctFromConfirmedEmpty() throws Exception {
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, assertThrows(ImportFailure.class,
                () -> source(pageWithoutTrackSection(1)).importPlaylist(new PlaylistLink(URL), () -> {})).code());
        ProviderPlaylist empty = source(pageWithoutTrackSection(0)).importPlaylist(new PlaylistLink(URL), () -> {});
        assertTrue(empty.countVerified());
        assertTrue(empty.tracks().isEmpty());
    }

    @Test public void emptyPlaylistIsValidWhenTheProviderConfirmsZero() throws Exception {
        ProviderPlaylist playlist = source(page(0)).importPlaylist(new PlaylistLink(URL), () -> {});
        assertTrue(playlist.countVerified());
        assertTrue(playlist.tracks().isEmpty());
    }

    @Test public void unsupportedLinksAndCancellationNeverFetchPages() {
        AtomicInteger requests = new AtomicInteger();
        AppleMusicPlaylistImporter source = new AppleMusicPlaylistImporter((url, stop) -> {
            requests.incrementAndGet();
            return "";
        });
        for (String invalid : List.of("http://music.apple.com/us/playlist/example/" + ID,
                "https://music.apple.com.evil.example/us/playlist/example/" + ID,
                "https://user@music.apple.com/us/playlist/example/" + ID,
                "https://music.apple.com:443/us/playlist/example/" + ID,
                "https://music.apple.com/us/album/example/123",
                "https://example.com/us/playlist/example/" + ID)) {
            assertThrows(IllegalArgumentException.class, () -> source.importPlaylist(new PlaylistLink(invalid), () -> {}));
        }
        assertThrows(InterruptedException.class,
                () -> source.importPlaylist(new PlaylistLink(URL), () -> { throw new InterruptedException(); }));
        assertEquals(0, requests.get());
    }

    private static AppleMusicPlaylistImporter source(String html) {
        return new AppleMusicPlaylistImporter((url, stop) -> html);
    }

    public static JSONObject item(String id, String title) throws Exception {
        return new JSONObject().put("title", title).put("artistName", "Artist").put("duration", 185_900)
                .put("contentDescriptor", descriptor(id).put("kind", "song")
                        .put("url", "https://music.apple.com/us/album/example/456?i=" + id))
                .put("tertiaryLinks", new JSONArray().put(new JSONObject().put("title", "Album")));
    }

    private static JSONObject descriptor(String id) throws Exception {
        return new JSONObject().put("identifiers", new JSONObject().put("storeAdamID", id));
    }

    public static String page(int expected, Object... items) throws Exception {
        JSONObject header = new JSONObject().put("itemKind", "containerDetailHeaderLockup")
                .put("items", new JSONArray().put(new JSONObject().put("title", "Example & Friends")
                        .put("trackCount", expected).put("contentDescriptor", descriptor(ID))));
        JSONObject tracks = new JSONObject().put("itemKind", "trackLockup")
                .put("containerContentDescriptor", descriptor(ID)).put("items", new JSONArray(items));
        JSONObject recommendations = new JSONObject().put("itemKind", "trackLockup")
                .put("containerContentDescriptor", descriptor("pl.OTHER"))
                .put("items", new JSONArray().put(item("999", "Recommendation")));
        JSONObject data = new JSONObject().put("data", new JSONArray().put(new JSONObject()
                .put("data", new JSONObject().put("sections",
                        new JSONArray().put(header).put(recommendations).put(tracks)))));
        return "<html><script type='application/json' id='serialized-server-data'>"
                + data + "</script></html>";
    }

    private static String pageWithoutTrackSection(int expected) throws Exception {
        String html = page(expected);
        int start = html.indexOf('>') + 1;
        start = html.indexOf('>', start) + 1;
        JSONObject data = new JSONObject(html.substring(start, html.indexOf("</script>")));
        data.getJSONArray("data").getJSONObject(0).getJSONObject("data").getJSONArray("sections").remove(2);
        return "<script id='serialized-server-data'>" + data + "</script>";
    }
}
