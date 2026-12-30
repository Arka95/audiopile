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
