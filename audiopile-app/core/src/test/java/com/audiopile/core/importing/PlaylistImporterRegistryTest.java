package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import com.audiopile.core.importing.providers.amazon.AmazonLinks;
import com.audiopile.core.importing.providers.apple.AppleMusicLinks;
import com.audiopile.core.importing.providers.apple.AppleMusicPlaylistImporter;
import com.audiopile.core.importing.providers.apple.AppleMusicPlaylistImporterTest;
import com.audiopile.core.importing.providers.spotify.SpotifyPlaylistImporter;
import com.audiopile.core.importing.providers.youtube.YouTubePlaylistImporter;
import com.audiopile.core.importing.providers.youtube.YouTubePlaylistImporterTest;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static org.junit.Assert.*;
/** Checks type detection and runtime importer dispatch without browsers, models or network. */
public class PlaylistImporterRegistryTest {
    @Test public void detectsProvidersIndependentlyOfInstalledImporters() {
        assertEquals(Provider.AMAZON, new PlaylistLink(" https://music.amazon.in/playlists/ONE ").type());
        assertEquals(Provider.APPLE, new PlaylistLink("https://music.apple.com/us/playlist/name/pl.one").type());
        assertEquals(Provider.SPOTIFY, new PlaylistLink("https://open.spotify.com/playlist/ONE").type());
        assertEquals(Provider.YOUTUBE, new PlaylistLink("https://music.youtube.com/playlist?list=ONE").type());
        assertEquals(Provider.UNKNOWN, new PlaylistLink("https://music.apple.com.evil.example/pl.one").type());
        assertThrows(IllegalArgumentException.class,
                () -> new PlaylistLink("https://open.spotify.com/playlist/ONE", Provider.APPLE));
    }

    @Test public void registeredSubclassAddsBehaviorWithoutChangingTheRegistry() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ProviderPlaylistImporter custom = new ProviderPlaylistImporter(Provider.SPOTIFY) {
            protected String canonicalUrl(String url) { return url.split("\\?", 2)[0]; }
            protected ProviderPlaylist extract(PlaylistLink playlist, ICancellation cancellation) {
                calls.incrementAndGet();
                return new ProviderPlaylist(playlist, "Synthetic playlist", List.of(), true, 0);
            }
        };
        PlaylistImporterRegistry registry = new PlaylistImporterRegistry(List.of(custom));
        PlaylistLink request = new PlaylistLink("https://open.spotify.com/playlist/ONE?si=share");
        ProviderPlaylist result = registry.importPlaylist(request, () -> {});
        assertEquals("https://open.spotify.com/playlist/ONE", result.source().url());
        assertEquals(Provider.SPOTIFY, result.source().type());
        assertEquals(1, calls.get());
        assertThrows(IllegalArgumentException.class,
                () -> registry.importPlaylist(new PlaylistLink("https://www.youtube.com/playlist?list=ONE"), () -> {}));
    }

    @Test public void rejectsDuplicateRegistrationsAndWrongProviderRedirects() {
        ProviderPlaylistImporter apple = new AppleMusicPlaylistImporter((url, stop) -> "");
        assertThrows(IllegalArgumentException.class, () -> new PlaylistImporterRegistry(List.of(apple, apple)));
        assertThrows(IllegalArgumentException.class, () -> AppleMusicLinks.redirect(
                "https://music.apple.com/us/playlist/name/pl.one",
                "https://example.com/us/playlist/name/pl.one"));
        assertThrows(ImportFailure.class, () -> AppleMusicLinks.redirect(
                "https://music.apple.com/us/playlist/name/pl.one",
                "https://music.apple.com/us/playlist/name/pl.other"));
    }

    @Test public void pastedLinksAreValidatedAndDeduplicatedWithoutExtraction() {
        IPlaylistPageReader reader = (url, stop) -> { throw new AssertionError("Validation must remain offline"); };
        PlaylistImporterRegistry registry = new PlaylistImporterRegistry(List.of(
                new AppleMusicPlaylistImporter(reader), new SpotifyPlaylistImporter(reader),
                new YouTubePlaylistImporter((playlist, stop) -> {
                    throw new AssertionError("Validation must remain offline");
                })));
        String spotify = "https://open.spotify.com/playlist/37i9dQZF1DWXRqgorJj26U";
        assertTrue(registry.fromText(List.of("", "   ", "https://example.com/playlist/ONE",
                "https://open.spotify.com/track/37i9dQZF1DWXRqgorJj26U",
                "https://music.youtube.com", "https://www.youtube.com/watch?v=abcdefghijk")).isEmpty());
        List<PlaylistLink> parsed = registry.fromText(List.of(" " + spotify + "?si=share ",
                spotify, "https://music.apple.com/us/playlist/name/pl.one",
                YouTubePlaylistImporterTest.MUSIC_URL, YouTubePlaylistImporterTest.URL));
        assertEquals(List.of(Provider.SPOTIFY, Provider.APPLE, Provider.YOUTUBE),
                parsed.stream().map(PlaylistLink::type).toList());
    }

    @Test public void mixedAmazonAndAppleSharesRouteAndExtract() throws Exception {
        AtomicInteger amazonReads = new AtomicInteger();
        ProviderPlaylistImporter amazon = new ProviderPlaylistImporter(Provider.AMAZON) {
            protected String canonicalUrl(String url) { return AmazonLinks.canonical(url); }
            protected ProviderPlaylist extract(PlaylistLink playlist, ICancellation stop) {
                amazonReads.incrementAndGet();
                return new ProviderPlaylist(playlist, "Amazon", List.of(), true, 0);
            }
        };
        String appleUrl = "https://music.apple.com/us/playlist/example/pl.u-Example123";
        String applePage = AppleMusicPlaylistImporterTest.page(1, AppleMusicPlaylistImporterTest.item("123", "First"));
        PlaylistImporterRegistry sources = new PlaylistImporterRegistry(List.of(amazon,
                new AppleMusicPlaylistImporter((url, stop) -> applePage)));
        List<PlaylistLink> parsed = sources.fromText(List.of("Listen https://music.amazon.in/playlists/ONE?ref=share "
                + "https://music.amazon.com/user-playlists/TWO. https://music.amazon.in/playlists/ONE "
                + appleUrl + "?app=music " + appleUrl + ". https://evil.example/playlist/WRONG"));
        assertEquals(List.of(new PlaylistLink("https://music.amazon.in/playlists/ONE"),
                new PlaylistLink("https://music.amazon.com/user-playlists/TWO"), new PlaylistLink(appleUrl)), parsed);
        assertEquals("apple:123", sources.importPlaylist(parsed.get(2), () -> {}).tracks().get(0).trackId());
        assertEquals(0, amazonReads.get());
        assertEquals("Amazon", sources.importPlaylist(parsed.get(0), () -> {}).name());
        assertEquals(1, amazonReads.get());
        assertThrows(IllegalArgumentException.class,
                () -> sources.importPlaylist(new PlaylistLink("https://example.com/playlist/unknown"), () -> {}));
    }
}
