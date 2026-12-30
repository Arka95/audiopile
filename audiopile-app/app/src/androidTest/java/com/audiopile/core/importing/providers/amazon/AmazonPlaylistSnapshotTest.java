package com.audiopile.core.importing.providers.amazon;

import android.annotation.SuppressLint;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.ProviderPlaylist;

import org.json.JSONObject;
import org.json.JSONTokener;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Exercises the core Amazon snapshot script inside a real WebView against isolated legacy and React fixtures.
 * The test lives in core's package because the script and its collector are package-private there; the
 * JVM tests of core cannot run JavaScript, so this is the only check that the script itself still parses rows.
 */
@RunWith(AndroidJUnit4.class)
public class AmazonPlaylistSnapshotTest {
    private static final String URL = "https://music.amazon.in/playlists/fixture";

    @Test public void reactRowsKeepStableIdsPositionsAndPlaylistScopedMetadata() throws Exception {
        ProviderPlaylist result = extract("""
                <h3 data-testid="PageHeaderMetadata_Headline">Fixture playlist</h3>
                <div data-testid="PageHeaderMetadata_TertiaryBox_TrackCount">2 SONGS</div>
                <script>
                for (let index = 0; index < 3; index++) {
                  const row = document.createElement('button');
                  row.setAttribute('data-testid', 'ListItem');
                  row.__reactFiber$fixture = {return: {memoizedProps: {
                    index,
                    playlistRef: {id: index === 2 ? 'another-playlist' : 'fixture'},
                    totalCount: 2,
                    trackRef: {
                      __typename: 'Track', id: 'B000000001', title: 'Repeated song',
                      contributingArtists: {edges: [{node: {name: 'Artist'}}]},
                      album: {title: 'Album'}, duration: 123,
                      images: [{url: 'https://images.example/64.jpg', width: 64},
                        {url: 'https://images.example/512.jpg', width: 512},
                        {url: 'https://images.example/256.jpg', width: 256}]
                    }
                  }}};
                  document.body.appendChild(row);
                }
                </script>
                """);
        assertTrue(result.countVerified());
        assertEquals(2, result.tracks().size());
        assertEquals("Fixture playlist", result.name());
        assertEquals("B000000001", result.tracks().get(0).trackId());
        assertEquals("B000000001", result.tracks().get(1).trackId());
        assertEquals(1, result.tracks().get(0).position());
        assertEquals(2, result.tracks().get(1).position());
        assertEquals("Artist", result.tracks().get(0).artist());
        assertEquals("Album", result.tracks().get(0).album());
        assertEquals(123, result.tracks().get(0).durationSeconds());
        assertEquals("https://images.example/256.jpg", result.tracks().get(0).coverArtUrl());
    }

    @Test public void legacyRowsRemainReadable() throws Exception {
        ProviderPlaylist result = extract("""
                <music-detail-header headline="Legacy playlist" tertiary-text="1 song"></music-detail-header>
                <music-image-row primary-text="Song" primary-href="/albums/ALBUM?trackAsin=B000000001"
                    secondary-text-1="Artist" secondary-text-2="Album">
                  <span class="index">1</span><span class="col4">2:03</span>
                </music-image-row>
                """);
        assertTrue(result.countVerified());
        assertEquals("Legacy playlist", result.name());
        assertEquals("B000000001", result.tracks().get(0).trackId());
        assertEquals(123, result.tracks().get(0).durationSeconds());
    }

    @Test public void changedReactRowsExposeEvidenceOfUnreadableTracks() throws Exception {
        JSONObject snapshot = snapshot("""
                <h3 data-testid="PageHeaderMetadata_Headline">Fixture playlist</h3>
                <div data-testid="PageHeaderMetadata_TertiaryBox_TrackCount">2 songs</div>
                <button data-testid="ListItem">Track with changed metadata</button>
                """);
        assertFalse(snapshot.getBoolean("ready"));
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.observe(snapshot);
        assertEquals(ImportFailure.Code.SOURCE_FORMAT_CHANGED, collector.timeoutFailure().code());
    }

    private static ProviderPlaylist extract(String html) throws Exception {
        JSONObject snapshot = snapshot(html);
        assertTrue("The playlist must be recognized.", snapshot.getBoolean("ready"));
        AmazonPlaylistImporter.Collector collector = new AmazonPlaylistImporter.Collector(URL);
        collector.add(snapshot);
        return collector.playlist(false);
    }

    /** Evaluate the same snapshot used by imports inside a network-blocked WebView.
     * The browser is always destroyed and no library files or settings are touched.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private static JSONObject snapshot(String html) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        AtomicReference<WebView> browser = new AtomicReference<>();
        AtomicReference<String> result = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        try {
            instrumentation.runOnMainSync(() -> {
                WebView web = new WebView(instrumentation.getTargetContext());
                browser.set(web);
                web.getSettings().setJavaScriptEnabled(true);
                web.getSettings().setBlockNetworkLoads(true);
                web.setWebViewClient(new WebViewClient() {
                    @Override public void onPageFinished(WebView view, String url) {
                        view.evaluateJavascript(AmazonPlaylistImporter.SNAPSHOT, encoded -> {
                            result.set(encoded);
                            done.countDown();
                        });
                    }
                });
                web.loadDataWithBaseURL(URL, "<!doctype html><html><body>" + html + "</body></html>",
                        "text/html", "UTF-8", null);
            });
            assertTrue("The fixture must finish without network.", done.await(10, TimeUnit.SECONDS));
            return new JSONObject(String.valueOf(new JSONTokener(result.get()).nextValue()));
        } finally {
            instrumentation.runOnMainSync(() -> {
                if (browser.get() != null) browser.get().destroy();
            });
        }
    }
}
