package com.audiopile.app.importing.providers.amazon;

import com.audiopile.app.importing.ImportFailure;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.PlaylistImporter;
import com.audiopile.app.importing.PlaylistType;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.SongRetryHandler;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads public Amazon playlist DOM rows in an isolated, bounded, main-thread WebView session. */
public final class AmazonPlaylistImporter extends PlaylistImporter {
    private static final long TOTAL_TIMEOUT_MS = 300_000;
    private static final long CONTENT_TIMEOUT_MS = 75_000;
    private static final int MAX_SCROLLS = 300;
    private static final int MAX_ROWS = 20_000;
    private static final Pattern COUNT = Pattern.compile("([\\d,]+)\\s+(?:songs?|tracks?)\\b",
            Pattern.CASE_INSENSITIVE);
    static final String SNAPSHOT = """
            (() => {
              const h = document.querySelector('music-detail-header[headline]');
              const legacyReady = !!document.querySelector(
                'music-detail-header[headline], music-vertical-item[primary-href], ' +
                'music-image-row[primary-text], .music-primary-text');
              const legacyRows = [...document.querySelectorAll(
                'music-image-row[primary-text][primary-href]')].map(e => ({
                  href: e.getAttribute('primary-href') || '',
                  title: e.getAttribute('primary-text') || '',
                  artist: e.getAttribute('secondary-text-1') || '',
                  album: e.getAttribute('secondary-text-2') || '',
                  artwork: e.getAttribute('image-src') || '',
                  key: e.getAttribute('data-key') || '',
                  position: e.querySelector('.index')?.textContent.trim() || '',
                  duration: e.querySelector('.col4')?.textContent.trim() || ''
              }));
              const headline = document.querySelector('[data-testid="PageHeaderMetadata_Headline"]');
              const playlistId = location.pathname.split('/').filter(Boolean).pop();
              const candidateRows = document.querySelectorAll(
                'music-image-row, [data-testid="ListItem"]').length;
              let name = headline?.textContent.trim() || '';
              let total = document.querySelector(
                '[data-testid="PageHeaderMetadata_TertiaryBox_TrackCount"]')?.textContent.trim() || '';
              const modernRows = [];
              for (const e of document.querySelectorAll('[data-testid="ListItem"]')) {
                let fiber = e[Object.keys(e).find(k => k.startsWith('__reactFiber$'))];
                for (let depth = 0; fiber && depth < 32; depth++, fiber = fiber.return) {
                  const p = fiber.memoizedProps;
                  const t = p?.trackRef;
                  if (t?.__typename !== 'Track' || !/^[A-Z0-9]{10}$/.test(t.id || '') ||
                      p.playlistRef?.id !== playlistId) continue;
                  if (!name) name = p.playlistRef.title || '';
                  if (!total && Number.isInteger(p.totalCount)) total = p.totalCount + ' songs';
                  const images = (t.images || []).filter(i => i.url && i.width > 0);
                  const rank = i => i.width >= 256 ? i.width : 1000000 - i.width;
                  images.sort((a, b) => rank(a) - rank(b));
                  const seconds = Math.max(0, Math.floor(Number(t.duration) || 0));
                  const position = Number.isInteger(p.index) && p.index >= 0
                    ? String(p.index + 1)
                    : e.querySelector('[aria-label^="Track "]')?.getAttribute('aria-label')
                        .replace(/[^0-9]/g, '') || '';
                  modernRows.push({
                    href: '/tracks/' + t.id, title: t.title || '',
                    artist: (t.contributingArtists?.edges || []).map(a => a.node?.name)
                      .filter(Boolean).join(', '),
                    album: t.album?.title || '',
                    artwork: images[0]?.url || e.querySelector('img')?.src || '',
                    key: '', position,
                    duration: Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0')
                  });
                  break;
                }
              }
              const rows = legacyRows.length ? legacyRows : modernRows;
              const ready = legacyReady || (!!headline &&
                (modernRows.length > 0 || /^0\\s+(songs?|tracks?)\\b/i.test(total)));
              return JSON.stringify({ready, rows, title: document.title,
                playlistHeader: !!(h || headline), candidateRows,
                name: h?.getAttribute('headline') || name,
                artwork: h?.getAttribute('image-src') ||
                  document.querySelector('[data-testid="Tile_ImageBackground"] img')?.src || '',
                total: h?.getAttribute('tertiary-text') || total});
            })()
            """;
    private static final String SCROLL = """
            (() => {
              let moved = false;
              const scrollers = new Set([document.scrollingElement,
                ...[...document.querySelectorAll('*')].filter(e =>
                  e.clientHeight > 0 && e.scrollHeight > e.clientHeight + 4 &&
                  ['auto', 'scroll'].includes(getComputedStyle(e).overflowY))]);
              for (const e of scrollers) {
                if (!e) continue;
                const before = e.scrollTop;
                e.scrollTop += Math.max(100, e.clientHeight * 0.8);
                moved = moved || e.scrollTop > before;
              }
              return moved;
            })()
            """;

    private final Context context;

    public AmazonPlaylistImporter(Context context) {
        super(PlaylistType.AMAZON);
        this.context = context.getApplicationContext();
    }

    @Override protected String canonicalUrl(String url) {
        return AmazonLinks.canonical(url);
    }

    /** Block only the calling worker while main-thread callbacks collect and scroll virtual rows.
     * Cancellation, deadlines, navigation failures and renderer loss all dispose this session only.
     */
    @Override
    protected RemotePlaylist extract(Playlist playlist, SongRetryHandler.Cancellation cancellation) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Read playlists from a background worker.");
        }
        cancellation.check();
        Session session = new Session(playlist.url());
        session.main.post(session::start);
        try {
            while (!session.done.await(200, TimeUnit.MILLISECONDS)) {
                cancellation.check();
                if (SystemClock.uptimeMillis() >= session.deadline) {
                    throw unavailable("The public playlist extraction timed out.");
                }
            }
            cancellation.check();
            if (session.failure != null) {
                throw session.failure;
            }
            return session.result;
        } finally {
            session.closed.set(true);
            session.main.post(session::dispose);
        }
    }

    private static ImportFailure unavailable(String message) {
        return new ImportFailure(ImportFailure.Code.SOURCE_UNAVAILABLE, -1, message);
    }

    /** Owns one WebView; mutable browser state is confined to the Android main looper. */
    private final class Session {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicBoolean closed = new AtomicBoolean();
        private final long started = SystemClock.uptimeMillis();
        private final long deadline = started + TOTAL_TIMEOUT_MS;
        private final Collector collector;
        private WebView web;
        private boolean loaded;
        private boolean settled;
        private int scrolls;
        private int stable;
        private Exception failure;
        private RemotePlaylist result;

        private Session(String url) {
            collector = new Collector(url);
        }

        @SuppressLint("SetJavaScriptEnabled")
        private void start() {
            if (closed.get()) {
                return;
            }
            try {
                web = new WebView(context);
                WebSettings settings = web.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setDomStorageEnabled(true);
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
                settings.setJavaScriptCanOpenWindowsAutomatically(false);
                settings.setSupportMultipleWindows(false);
                settings.setMediaPlaybackRequiresUserGesture(true);
                settings.setUseWideViewPort(true);
                settings.setLoadWithOverviewMode(true);
                // A desktop viewport exposes playlist rows instead of app-install landing pages.
                settings.setUserAgentString(settings.getUserAgentString()
                        .replaceAll("\\(Linux;[^)]*\\)", "(X11; Linux x86_64)")
                        .replace(" Version/4.0", "").replace(" Mobile", ""));
                web.measure(android.view.View.MeasureSpec.makeMeasureSpec(1280,
                                android.view.View.MeasureSpec.EXACTLY),
                        android.view.View.MeasureSpec.makeMeasureSpec(1920,
                                android.view.View.MeasureSpec.EXACTLY));
                web.layout(0, 0, 1280, 1920);
                web.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                        if (!request.isForMainFrame()) {
                            return false;
                        }
                        return !allowed(request.getUrl().toString());
                    }

                    @Override
                    public void onPageStarted(WebView view, String url, Bitmap favicon) {
                        loaded = false;
                        allowed(url);
                    }

                    @Override
                    public void onPageFinished(WebView view, String url) {
                        loaded = true;
                    }

                    @Override
                    public void onReceivedError(WebView view, WebResourceRequest request,
                                                WebResourceError error) {
                        if (request.isForMainFrame()) {
                            finish(null, unavailable("The public playlist page could not be loaded."));
                        }
                    }

                    @Override
                    public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                        finish(null, unavailable("The playlist browser renderer stopped."));
                        return true;
                    }
                });
                web.loadUrl(collector.url);
                main.postDelayed(this::poll, 750);
            } catch (Exception exception) {
                finish(null, unavailable("The playlist browser could not be initialized."));
            }
        }

        private boolean allowed(String url) {
            if (closed.get()) {
                return false;
            }
            if (!AmazonLinks.isAmazonPage(url)) {
                finish(null, unavailable("The playlist redirected outside Amazon Music."));
                return false;
            }
            String path = URI.create(url).getPath();
            if (path.contains("signin") || path.contains("sign-in") || path.startsWith("/ap/")) {
                finish(null, new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, -1,
                        "A public playlist must be accessible without signing in."));
                return false;
            }
            return true;
        }

        private void poll() {
            if (closed.get()) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (now >= deadline || (!settled && now - started >= CONTENT_TIMEOUT_MS)) {
                finish(null, collector.timeoutFailure());
                return;
            }
            if (!loaded) {
                main.postDelayed(this::poll, 750);
                return;
            }
            try {
                web.evaluateJavascript(SNAPSHOT, this::snapshot);
            } catch (Exception exception) {
                finish(null, unavailable("The playlist page could not be inspected."));
            }
        }

        private void snapshot(String encoded) {
            if (closed.get()) {
                return;
            }
            try {
                Object decoded = new JSONTokener(encoded).nextValue();
                JSONObject snapshot = new JSONObject(String.valueOf(decoded));
                collector.observe(snapshot);
                if (!snapshot.optBoolean("ready")) {
                    main.postDelayed(this::poll, 750);
                    return;
                }
                if (!settled) {
                    settled = true;
                    main.postDelayed(this::poll, 1500);
                    return;
                }
                int before = collector.size();
                collector.add(snapshot);
                web.evaluateJavascript(SCROLL, moved -> {
                    if (closed.get()) {
                        return;
                    }
                    stable = !"true".equals(moved) && collector.size() == before ? stable + 1 : 0;
                    scrolls++;
                    if (stable >= 4 || scrolls >= MAX_SCROLLS) {
                        try {
                            finish(collector.playlist(scrolls >= MAX_SCROLLS), null);
                        } catch (ImportFailure failure) {
                            finish(null, failure);
                        }
                    } else {
                        main.postDelayed(this::poll, 750);
                    }
                });
            } catch (Exception exception) {
                finish(null, exception instanceof ImportFailure ? exception
                        : unavailable("The public playlist rows could not be read."));
            }
        }

        private void finish(RemotePlaylist playlist, Exception exception) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            result = playlist;
            failure = exception;
            try {
                dispose();
            } finally {
                done.countDown();
            }
        }

        private void dispose() {
            main.removeCallbacksAndMessages(null);
            WebView browser = web;
            web = null;
            if (browser == null) {
                return;
            }
            try {
                browser.stopLoading();
                browser.setWebViewClient(new WebViewClient());
                browser.removeAllViews();
            } catch (RuntimeException ignored) {
                // A failed renderer may reject further browser operations.
            } finally {
                try {
                    browser.destroy();
                } catch (RuntimeException ignored) {
                    // This session must still release its waiters if WebView is already destroyed.
                }
            }
        }
    }

    /** Merges virtualized snapshots by playlist slot, retaining repeated recordings and count evidence. */
    static final class Collector {
        private final String url;
        private final Map<String, RemoteTrack> rows = new LinkedHashMap<>();
        private String name = "";
        private String artwork = "";
        private int expected = -1;
        private boolean trackEvidence;

        Collector(String url) {
            this.url = url;
        }

        int size() {
            return rows.size();
        }

        void observe(JSONObject snapshot) {
            int count = advertisedCount(snapshot);
            if (snapshot.optBoolean("playlistHeader")
                    && (count > 0 || (count < 0 && snapshot.optInt("candidateRows") > 0))) {
                trackEvidence = true;
            }
        }

        void add(JSONObject snapshot) throws JSONException {
            observe(snapshot);
            if (!snapshot.optString("artwork").isBlank()) artwork = snapshot.optString("artwork");
            String headline = snapshot.optString("name");
            if (!headline.isBlank()) {
                name = headline;
            } else if (name.isBlank()) {
                name = snapshot.optString("title");
            }
            int count = advertisedCount(snapshot);
            if (count >= 0) expected = count;
            JSONArray entries = snapshot.optJSONArray("rows");
            if (entries == null) {
                return;
            }
            for (int index = 0; index < entries.length(); index++) {
                JSONObject row = entries.getJSONObject(index);
                String href = row.optString("href");
                String id = songId(href);
                if (id.isEmpty() && !href.matches("^/(?:albums|tracks|songs)/.*")) {
                    continue;
                }
                if (row.optString("title").isBlank() || row.optString("artist").isBlank()) {
                    continue;
                }
                String position = row.optString("position");
                String key = !position.isBlank() ? "position:" + position
                        : !row.optString("key").isBlank() ? "key:" + row.optString("key")
                        : "metadata:" + new JSONArray(List.of(href, row.optString("title"),
                                row.optString("artist"), row.optString("album")));
                if (rows.size() >= MAX_ROWS && !rows.containsKey(key)) {
                    throw new JSONException("Playlist row limit exceeded.");
                }
                RemoteTrack previous = rows.get(key);
                String image = row.optString("artwork");
                if (image.isBlank() && previous != null) image = previous.artworkUrl();
                rows.put(key, new RemoteTrack(id, row.optString("title"), row.optString("artist"),
                        row.optString("album"), position.matches("\\d{1,8}")
                        ? Integer.parseInt(position) : Integer.MAX_VALUE,
                        duration(row.optString("duration")), URI.create(url).resolve(href).toString(),
                        image, ""));
            }
        }

        ImportFailure timeoutFailure() {
            if (unreadableTracks()) {
                return ImportFailure.sourceFormatChanged("The Amazon playlist tracks could not be read.");
            }
            if (!rows.isEmpty()) {
                return ImportFailure.sourceIncomplete("The Amazon playlist could not be read completely.");
            }
            return unavailable("The public playlist content did not become ready.");
        }

        private boolean unreadableTracks() {
            return rows.isEmpty() && expected != 0 && trackEvidence;
        }

        private static int advertisedCount(JSONObject snapshot) {
            Matcher count = COUNT.matcher(snapshot.optString("total"));
            if (!count.find()) return -1;
            try {
                long value = Long.parseLong(count.group(1).replace(",", ""));
                return (int) Math.min(value, Integer.MAX_VALUE);
            } catch (NumberFormatException ignored) {
                return -1;
            }
        }

        RemotePlaylist playlist(boolean capped) throws ImportFailure {
            if (unreadableTracks()) {
                throw ImportFailure.sourceFormatChanged("The Amazon playlist tracks could not be read.");
            }
            List<RemoteTrack> sorted = new ArrayList<>(rows.values());
            sorted.sort(Comparator.comparingInt(RemoteTrack::position));
            List<RemoteTrack> tracks = new ArrayList<>();
            for (RemoteTrack track : sorted) {
                tracks.add(new RemoteTrack(track.songId(), track.title(), track.artist(), track.album(),
                        track.position() == Integer.MAX_VALUE ? tracks.size() + 1 : track.position(),
                        track.durationSeconds(), track.songUrl(), track.artworkUrl(), ""));
            }
            if (capped || expected < 0 || expected != tracks.size()) {
                throw ImportFailure.sourceIncomplete("The Amazon playlist could not be verified completely.");
            }
            return new RemotePlaylist(url, name.isBlank() ? "Amazon Music playlist" : name,
                    tracks, true, expected, artwork);
        }
    }

    private static String songId(String href) {
        try {
            URI uri = URI.create(href);
            for (String part : String.valueOf(uri.getRawQuery()).split("&")) {
                String[] pair = part.split("=", 2);
                if (pair.length == 2 && pair[0].equals("trackAsin")) {
                    String id = URLDecoder.decode(pair[1], StandardCharsets.UTF_8.name());
                    if (!id.isEmpty()) {
                        return id;
                    }
                }
            }
            Matcher path = Pattern.compile("^/(?:tracks|songs)/([^/]+)/?$").matcher(uri.getPath());
            return path.matches() ? path.group(1) : "";
        } catch (Exception exception) {
            return "";
        }
    }

    private static long duration(String text) {
        if (!text.matches("\\d{1,4}(?::\\d{1,2}){1,2}")) {
            return 0;
        }
        long seconds = 0;
        for (String part : text.split(":")) {
            seconds = seconds * 60 + Long.parseLong(part);
        }
        return seconds;
    }
}
