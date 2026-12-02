package com.audiopile.app.importing;

import com.audiopile.app.importing.providers.apple.AppleMusicLinks;
import com.audiopile.app.importing.providers.apple.AppleMusicPlaylistImporter;
import com.audiopile.app.importing.providers.apple.AppleMusicPlaylistImporterTest;
import com.audiopile.app.importing.providers.amazon.AmazonLinks;
import com.audiopile.app.importing.providers.spotify.SpotifyPlaylistImporter;
import com.audiopile.app.importing.providers.youtube.YouTubePlaylistImporter;
import com.audiopile.app.importing.providers.youtube.YouTubePlaylistImporterTest;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Checks type detection and runtime importer dispatch without browsers, models or network. */
public class PlaylistImporterRegistryTest {
    @Test public void detectsProvidersIndependentlyOfInstalledImporters() {
        assertEquals(PlaylistType.AMAZON, new Playlist(" https://music.amazon.in/playlists/ONE ").type());
        assertEquals(PlaylistType.APPLE, new Playlist("https://music.apple.com/us/playlist/name/pl.one").type());
        assertEquals(PlaylistType.SPOTIFY, new Playlist("https://open.spotify.com/playlist/ONE").type());
        assertEquals(PlaylistType.YOUTUBE, new Playlist("https://music.youtube.com/playlist?list=ONE").type());
        assertEquals(PlaylistType.UNKNOWN, new Playlist("https://music.apple.com.evil.example/pl.one").type());
        assertThrows(IllegalArgumentException.class,
                () -> new Playlist("https://open.spotify.com/playlist/ONE", PlaylistType.APPLE));
    }

    @Test public void registeredSubclassAddsBehaviorWithoutChangingTheRegistry() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        PlaylistImporter custom = new PlaylistImporter(PlaylistType.SPOTIFY) {
            protected String canonicalUrl(String url) { return url.split("\\?", 2)[0]; }
            protected RemotePlaylist extract(Playlist playlist, SongRetryHandler.Cancellation cancellation) {
                calls.incrementAndGet();
                return new RemotePlaylist(playlist, "Synthetic playlist", List.of(), true, 0);
            }
        };
        PlaylistImporterRegistry registry = new PlaylistImporterRegistry(List.of(custom));
        Playlist request = new Playlist("https://open.spotify.com/playlist/ONE?si=share");
        RemotePlaylist result = registry.importPlaylist(request, () -> {});
        assertEquals("https://open.spotify.com/playlist/ONE", result.source().url());
        assertEquals(PlaylistType.SPOTIFY, result.source().type());
        assertEquals(1, calls.get());
        assertThrows(IllegalArgumentException.class,
                () -> registry.importPlaylist(new Playlist("https://www.youtube.com/playlist?list=ONE"), () -> {}));
    }

    @Test public void rejectsDuplicateRegistrationsAndWrongProviderRedirects() {
        PlaylistImporter apple = new AppleMusicPlaylistImporter((url, stop) -> "");
        assertThrows(IllegalArgumentException.class, () -> new PlaylistImporterRegistry(List.of(apple, apple)));
        assertThrows(IllegalArgumentException.class, () -> AppleMusicLinks.redirect(
                "https://music.apple.com/us/playlist/name/pl.one",
                "https://example.com/us/playlist/name/pl.one"));
        assertThrows(ImportFailure.class, () -> AppleMusicLinks.redirect(
                "https://music.apple.com/us/playlist/name/pl.one",
                "https://music.apple.com/us/playlist/name/pl.other"));
    }

    @Test public void pastedLinksAreValidatedAndDeduplicatedWithoutExtraction() {
        PlaylistPageReader reader = (url, stop) -> { throw new AssertionError("Validation must remain offline"); };
        PlaylistImporterRegistry registry = new PlaylistImporterRegistry(List.of(
                new AppleMusicPlaylistImporter(reader), new SpotifyPlaylistImporter(reader),
                new YouTubePlaylistImporter((playlist, stop) -> {
                    throw new AssertionError("Validation must remain offline");
                })));
        String spotify = "https://open.spotify.com/playlist/37i9dQZF1DWXRqgorJj26U";
        assertTrue(registry.fromText(List.of("", "   ", "https://example.com/playlist/ONE",
                "https://open.spotify.com/track/37i9dQZF1DWXRqgorJj26U",
                "https://music.youtube.com", "https://www.youtube.com/watch?v=abcdefghijk")).isEmpty());
        List<Playlist> parsed = registry.fromText(List.of(" " + spotify + "?si=share ",
                spotify, "https://music.apple.com/us/playlist/name/pl.one",
                YouTubePlaylistImporterTest.MUSIC_URL, YouTubePlaylistImporterTest.URL));
        assertEquals(List.of(PlaylistType.SPOTIFY, PlaylistType.APPLE, PlaylistType.YOUTUBE),
                parsed.stream().map(Playlist::type).toList());
    }

    @Test public void mixedAmazonAndAppleSharesRouteAndExtract() throws Exception {
        AtomicInteger amazonReads = new AtomicInteger();
        PlaylistImporter amazon = new PlaylistImporter(PlaylistType.AMAZON) {
            protected String canonicalUrl(String url) { return AmazonLinks.canonical(url); }
            protected RemotePlaylist extract(Playlist playlist, SongRetryHandler.Cancellation stop) {
                amazonReads.incrementAndGet();
                return new RemotePlaylist(playlist, "Amazon", List.of(), true, 0);
            }
        };
        String appleUrl = "https://music.apple.com/us/playlist/example/pl.u-Example123";
        String applePage = AppleMusicPlaylistImporterTest.page(1, AppleMusicPlaylistImporterTest.item("123", "First"));
        PlaylistImporterRegistry sources = new PlaylistImporterRegistry(List.of(amazon,
                new AppleMusicPlaylistImporter((url, stop) -> applePage)));
        List<Playlist> parsed = sources.fromText(List.of("Listen https://music.amazon.in/playlists/ONE?ref=share "
                + "https://music.amazon.com/user-playlists/TWO. https://music.amazon.in/playlists/ONE "
                + appleUrl + "?app=music " + appleUrl + ". https://evil.example/playlist/WRONG"));
        assertEquals(List.of(new Playlist("https://music.amazon.in/playlists/ONE"),
                new Playlist("https://music.amazon.com/user-playlists/TWO"), new Playlist(appleUrl)), parsed);
        assertEquals("apple:123", sources.importPlaylist(parsed.get(2), () -> {}).tracks().get(0).songId());
        assertEquals(0, amazonReads.get());
        assertEquals("Amazon", sources.importPlaylist(parsed.get(0), () -> {}).name());
        assertEquals(1, amazonReads.get());
        assertThrows(IllegalArgumentException.class,
                () -> sources.importPlaylist(new Playlist("https://example.com/playlist/unknown"), () -> {}));
    }
}
