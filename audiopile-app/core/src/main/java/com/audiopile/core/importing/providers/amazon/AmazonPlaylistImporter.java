package com.audiopile.core.importing.providers.amazon;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ProviderPlaylistImporter;
import com.audiopile.core.interfaces.IBrowserSession;
import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;
/**
 * Provider importer for public Amazon Music playlists, which have no static page data to parse.
 * It recognizes {@code /playlists/<id>} and {@code /user-playlists/<id>} links through
 * {@link AmazonLinks}, opens them in an isolated, bounded browser session, scrolls the virtualized
 * list while running {@link #SNAPSHOT} (a script that reads either the older {@code music-image-row}
 * attributes or the newer React row props) and merges the snapshots into Track entries (title,
 * artists, album, duration, CoverArt URL). It returns a {@link ProviderPlaylist} only when the row
 * count matches the count advertised by the page; otherwise it raises an {@link ImportFailure}.
 */
public final class AmazonPlaylistImporter extends ProviderPlaylistImporter {
    private static final long TOTAL_TIMEOUT_MS = 300_000;
    private static final long CONTENT_TIMEOUT_MS = 75_000;
    private static final int MAX_SCROLLS = 300;
    private static final int MAX_ROWS = 20_000;
    private static final Pattern COUNT = Pattern.compile("([\\d,]+)\\s+(?:songs?|tracks?)\\b",
            Pattern.CASE_INSENSITIVE);
    /**
     * Page script that returns a JSON string describing the playlist currently rendered.
     * Fields: {@code ready} (header or rows present), {@code rows} (href, title, artist, album,
     * coverArt, key, position, duration per Track), {@code name}, {@code coverArt}, {@code total}
     * (the "N songs" text), {@code playlistHeader} and {@code candidateRows} (evidence that tracks
     * exist). Older pages expose row data as element attributes; newer pages only in React fiber
     * props, which are walked upward (max 32 levels) from each list item to find the matching
     * track whose playlist id equals the URL's last path segment.
     */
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
                  coverArt: e.getAttribute('image-src') || '',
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
                  if (!total && Number.isInteger(p.totalCount)) total = p.totalCount + ' tracks';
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
                    coverArt: images[0]?.url || e.querySelector('img')?.src || '',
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
                coverArt: h?.getAttribute('image-src') ||
                  document.querySelector('[data-testid="Tile_ImageBackground"] img')?.src || '',
                total: h?.getAttribute('tertiary-text') || total});
            })()
            """;
    /**
     * Page script that scrolls every vertically scrollable element by about 80% of its height.
     * Returns true if any element actually moved, which lets the loop detect the end of the list.
     */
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

    /**
     * Page script that returns a JSON string describing the one audio a {@code /tracks/<id>} page shows.
     * Fields: {@code id} (last path segment), {@code title}, {@code artist}, {@code album}, {@code coverArt} and
     * {@code duration} in seconds (0 when unknown). Values come from the React {@code trackRef} with that id, found
     * by walking up from the page's elements; the album name, and anything missing there, comes from the page header.
     */
    static final String AUDIO_SNAPSHOT = """
            (() => {
              const id = location.pathname.split('/').filter(Boolean).pop() || '';
              const text = part => document.querySelector(
                '[data-testid="PageHeaderMetadata_' + part + '"]')?.textContent.trim() || '';
              let track = null;
              for (const e of document.querySelectorAll('[data-testid]')) {
                let fiber = e[Object.keys(e).find(k => k.startsWith('__reactFiber$'))];
                for (let depth = 0; fiber && depth < 32; depth++, fiber = fiber.return) {
                  const t = fiber.memoizedProps?.trackRef;
                  if (t?.__typename === 'Track' && t.id === id && t.title) { track = t; break; }
                }
                if (track) break;
              }
              const images = (track?.images || []).filter(i => i.url && i.width > 0);
              const rank = i => i.width >= 256 ? i.width : 1000000 - i.width;
              images.sort((a, b) => rank(a) - rank(b));
              return JSON.stringify({id, title: track?.title || text('Headline'),
                artist: (track?.contributingArtists?.edges || []).map(a => a.node?.name)
                  .filter(Boolean).join(', ') || text('Primary'),
                album: track?.album?.title || text('Album'),
                coverArt: images[0]?.url || '',
                duration: Math.max(0, Math.floor(Number(track?.duration) || 0))});
            })()
            """;

    private static final long POLL_INTERVAL_MS = 750;
    private static final long SETTLE_DELAY_MS = 1500;
    private static final int STABLE_SCROLLS = 4;

    private final IBrowserSession.IFactory browsers;

    /**
     * Creates the importer for {@link Provider#AMAZON}.
     * The factory opens one isolated browser session per import.
     */
    public AmazonPlaylistImporter(IBrowserSession.IFactory browsers) {
        super(Provider.AMAZON);
        this.browsers = browsers;
    }

    @Override protected String canonicalUrl(String url) {
        return AmazonLinks.canonical(url);
    }

    @Override protected LinkType linkType(String url) {
        return AmazonLinks.audioId(url).isEmpty() ? LinkType.PLAYLIST : LinkType.AUDIO;
    }

    @Override protected String canonicalAudioUrl(String url) {
        return AmazonLinks.canonicalAudio(url);
    }

    /**
     * Opens the track's page in an isolated browser and polls it until the title and artist are shown, then reads it
     * once more after a short wait so late values are included. Without them in time it fails as SOURCE_UNAVAILABLE.
     */
    @Override protected ProviderTrack extractAudio(String url, ICancellation cancellation) throws Exception {
        long started = System.nanoTime();
        try (IBrowserSession browser = browsers.open(AmazonPlaylistImporter::allowedNavigation)) {
            browser.load(url);
            boolean settled = false;
            while (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < CONTENT_TIMEOUT_MS) {
                cancellation.check();
                ProviderTrack track = loadedAmazonPage(browser) ? audio(url, snapshot(browser, AUDIO_SNAPSHOT)) : null;
                if (track != null && settled) return track;
                settled = track != null;
                Thread.sleep(settled ? SETTLE_DELAY_MS : POLL_INTERVAL_MS);
            }
            throw unavailable("The audio page did not become ready.");
        } catch (ImportFailure | InterruptedException stopped) {
            throw stopped;
        } catch (IOException | JSONException broken) {
            throw unavailable("The audio page could not be read from the browser.");
        }
    }

    /** Converts an {@link #AUDIO_SNAPSHOT} result into the requested Track, or null while the page does not show it yet. */
    static ProviderTrack audio(String url, JSONObject page) {
        String id = AmazonLinks.audioId(url);
        String title = page.optString("title").strip();
        String artist = page.optString("artist").strip();
        if (!id.equals(page.optString("id")) || title.isBlank() || artist.isBlank()) return null;
        return new ProviderTrack(id, title, artist, page.optString("album").strip(), 1,
                page.optLong("duration", 0), url, page.optString("coverArt"), "");
    }

    /** Loads the page in an isolated browser, then scrolls and snapshots it until the row list stops growing.
     * Cancellation, the overall deadline, navigation failures and browser loss all end this session only.
     */
    @Override
    protected ProviderPlaylist extract(PlaylistLink playlist, ICancellation cancellation) throws Exception {
        cancellation.check();
        Collector collector = new Collector(playlist.url());
        long started = System.nanoTime();
        try (IBrowserSession browser = browsers.open(AmazonPlaylistImporter::allowedNavigation)) {
            browser.load(playlist.url());
            boolean settled = false;
            int scrolls = 0;
            int stable = 0;
            while (true) {
                cancellation.check();
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                if (elapsed >= TOTAL_TIMEOUT_MS || (!settled && elapsed >= CONTENT_TIMEOUT_MS)) {
                    throw collector.timeoutFailure();
                }
                if (!loadedAmazonPage(browser)) {
                    Thread.sleep(POLL_INTERVAL_MS);
                    continue;
                }
                JSONObject snapshot = snapshot(browser, SNAPSHOT);
                collector.observe(snapshot);
                if (!snapshot.optBoolean("ready")) {
                    Thread.sleep(POLL_INTERVAL_MS);
                    continue;
                }
                if (!settled) {
                    // First ready snapshot: wait once so lazily rendered rows can appear before scrolling.
                    settled = true;
                    Thread.sleep(SETTLE_DELAY_MS);
                    continue;
                }
                int before = collector.size();
                collector.add(snapshot);
                boolean moved = "true".equals(browser.evaluate(SCROLL));
                stable = !moved && collector.size() == before ? stable + 1 : 0;
                // The list is finished after STABLE_SCROLLS rounds with no scroll movement and no new rows.
                scrolls++;
                if (stable >= STABLE_SCROLLS || scrolls >= MAX_SCROLLS) {
                    return collector.playlist(scrolls >= MAX_SCROLLS);
                }
                Thread.sleep(POLL_INTERVAL_MS);
            }
        } catch (ImportFailure failure) {
            throw failure;
        } catch (InterruptedException interrupted) {
            throw interrupted;
        } catch (IOException | JSONException broken) {
            throw unavailable("The public playlist could not be read from the browser.");
        }
    }

    /**
     * Returns true once the page has finished loading on an Amazon Music URL; false while loading.
     * Fails the import with SOURCE_UNAVAILABLE on a redirect off Amazon Music and with
     * AUTH_REQUIRED when the browser lands on a sign-in page (the playlist is not public).
     */
    private static boolean loadedAmazonPage(IBrowserSession browser) throws IOException, ImportFailure {
        if (!browser.loaded()) return false;
        String url = browser.url();
        if (!AmazonLinks.isAmazonPage(url)) {
            throw unavailable("The playlist redirected outside Amazon Music.");
        }
        String path = URI.create(url).getPath();
        if (path.contains("signin") || path.contains("sign-in") || path.startsWith("/ap/")) {
            throw new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, -1,
                    "A public playlist must be accessible without signing in.");
        }
        return true;
    }

    private static boolean allowedNavigation(String url) {
        return AmazonLinks.isAmazonPage(url);
    }

    /**
     * Runs {@link #SNAPSHOT} in the browser and parses its result into a JSON object.
     * The browser returns the script's string result possibly JSON-quoted, so it is unwrapped
     * with a tokener before parsing; malformed output raises {@link JSONException}.
     */
    private static JSONObject snapshot(IBrowserSession browser, String script) throws IOException, JSONException {
        Object decoded = new JSONTokener(browser.evaluate(script)).nextValue();
        return new JSONObject(String.valueOf(decoded));
    }

    /** Builds a SOURCE_UNAVAILABLE failure (no HTTP status) carrying the given user-facing message. */
    private static ImportFailure unavailable(String message) {
        return new ImportFailure(ImportFailure.Code.SOURCE_UNAVAILABLE, -1, message);
    }

    /**
     * Accumulates browser snapshots into one ordered Track list, because the page only renders
     * the rows currently scrolled into view. Rows are keyed by playlist position (or row key, or
     * metadata as a last resort) so repeated tracks stay distinct and re-seen rows update in place.
     * It also remembers name, CoverArt and the advertised track count used to verify completeness.
     */
    static final class Collector {
        private final String url;
        private final Map<String, ProviderTrack> rows = new LinkedHashMap<>();
        private String name = "";
        private String coverArt = "";
        private int expected = -1;
        private boolean trackEvidence;

        Collector(String url) {
            this.url = url;
        }

        int size() {
            return rows.size();
        }

        /**
         * Records whether a snapshot shows evidence that the playlist has tracks (a header with a
         * positive track count, or row candidates when no count is shown).
         * This later distinguishes an empty playlist from rows that could not be read.
         */
        void observe(JSONObject snapshot) {
            int count = advertisedCount(snapshot);
            if (snapshot.optBoolean("playlistHeader")
                    && (count > 0 || (count < 0 && snapshot.optInt("candidateRows") > 0))) {
                trackEvidence = true;
            }
        }

        /**
         * Merges one snapshot: updates name, CoverArt and expected count, then stores each row.
         * Rows without a recognizable Track link, title or artist are skipped; the slot key is the
         * row position, else its data key, else its metadata. Exceeding {@code MAX_ROWS} raises
         * {@link JSONException}. Cover art from an earlier sighting is kept when a later one lacks it.
         */
        void add(JSONObject snapshot) throws JSONException {
            observe(snapshot);
            if (!snapshot.optString("coverArt").isBlank()) coverArt = snapshot.optString("coverArt");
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
                String id = trackId(href);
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
                ProviderTrack previous = rows.get(key);
                String image = row.optString("coverArt");
                if (image.isBlank() && previous != null) image = previous.coverArtUrl();
                rows.put(key, new ProviderTrack(id, row.optString("title"), row.optString("artist"),
                        row.optString("album"), position.matches("\\d{1,8}")
                        ? Integer.parseInt(position) : Integer.MAX_VALUE,
                        duration(row.optString("duration")), URI.create(url).resolve(href).toString(),
                        image, ""));
            }
        }

        /**
         * Chooses the failure for a timed-out session from what was collected so far.
         * No readable rows despite evidence of tracks is SOURCE_FORMAT_CHANGED, some rows is
         * SOURCE_INCOMPLETE, and nothing at all is SOURCE_UNAVAILABLE.
         */
        ImportFailure timeoutFailure() {
            if (unreadableTracks()) {
                return ImportFailure.sourceFormatChanged("The Amazon playlist tracks could not be read.");
            }
            if (!rows.isEmpty()) {
                return ImportFailure.sourceIncomplete("The Amazon playlist could not be read completely.");
            }
            return unavailable("The public playlist content did not become ready.");
        }

        /** True when the page showed track evidence but no row could be parsed and the count is not zero. */
        private boolean unreadableTracks() {
            return rows.isEmpty() && expected != 0 && trackEvidence;
        }

        /**
         * Reads the track count from the snapshot's {@code total} text (for example "1,234 songs").
         * Returns -1 when no count is present or it is not a number; large values clamp to
         * {@link Integer#MAX_VALUE}.
         */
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

        /**
         * Builds the final playlist from the collected rows, sorted by position and renumbered
         * for rows that had no position. The playlist is flagged count-verified when the scroll was
         * not capped and the advertised count equals the number of Tracks; any other count still
         * returns every collected Track with the advertised count recorded. It raises
         * SOURCE_FORMAT_CHANGED when rows were unreadable. A blank name falls back to a default.
         */
        ProviderPlaylist playlist(boolean capped) throws ImportFailure {
            if (unreadableTracks()) {
                throw ImportFailure.sourceFormatChanged("The Amazon playlist tracks could not be read.");
            }
            List<ProviderTrack> sorted = new ArrayList<>(rows.values());
            sorted.sort(Comparator.comparingInt(ProviderTrack::position));
            List<ProviderTrack> tracks = new ArrayList<>();
            for (ProviderTrack track : sorted) {
                tracks.add(new ProviderTrack(track.trackId(), track.title(), track.artist(), track.album(),
                        track.position() == Integer.MAX_VALUE ? tracks.size() + 1 : track.position(),
                        track.durationSeconds(), track.trackUrl(), track.coverArtUrl(), ""));
            }
            boolean verified = !capped && expected >= 0 && expected == tracks.size();
            return new ProviderPlaylist(url, name.isBlank() ? "Amazon Music playlist" : name,
                    tracks, verified, expected, coverArt);
        }
    }

    /**
     * Extracts the Amazon track id (ASIN) from a row link.
     * Prefers a {@code trackAsin} query parameter (album links to a track), then a
     * {@code /tracks/<id>} or {@code /songs/<id>} path; returns an empty string when neither
     * exists or the link cannot be parsed.
     */
    private static String trackId(String href) {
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

    /**
     * Converts a displayed duration such as {@code 3:45} or {@code 1:02:03} to seconds.
     * Anything not matching {@code m:ss} or {@code h:mm:ss} yields 0 (unknown).
     */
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
