package com.audiopile.core.enrichment;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.enrichment.IMetadataSource.Album;
import com.audiopile.core.enrichment.IMetadataSource.Recording;
import com.audiopile.core.enrichment.SourceUnavailableException.Reason;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** The MusicBrainz source reads answers, spaces its requests and names why it stopped, using canned answers. */
public class MusicBrainzSourceTest {
    private static final String SEARCH = """
            {"recordings":[{"title":"Water","length":190000,"disambiguation":null,
             "artist-credit":[{"name":"Breaking Benjamin","artist":{"name":"Breaking Benjamin"}}],
             "releases":[{"title":"Saturate","status":"Official","date":"2002-08-27",
              "release-group":{"id":"g1","primary-type":"Album"}}]}]}""";
    private static final String GROUP = """
            {"genres":[{"name":"post-grunge","count":3}],"artist-credit":[{"name":"Breaking Benjamin",
             "artist":{"name":"Breaking Benjamin","genres":[{"name":"alternative metal","count":12}]}}]}""";

    private final Deque<Object> answers = new ArrayDeque<>();
    private final List<FakeConnection> opened = new ArrayList<>();
    private final List<Long> waits = new ArrayList<>();
    private long now;
    private String retryAfter = "7";
    private final MusicBrainzSource source = new MusicBrainzSource(url -> {
        FakeConnection connection = new FakeConnection(url, answers.remove());
        opened.add(connection);
        return connection;
    }, millis -> { waits.add(millis); now += millis; }, () -> now, () -> {});

    @Test public void answersAreReadAndRequestsAreSpacedOut() throws Exception {
        answers.add(SEARCH);
        answers.add(GROUP);

        Recording recording = source.recordings("Wa\"ter", List.of("Breaking Benjamin", "Other")).get(0);
        Album album = source.album("g1");
        source.album("g1");

        assertEquals("", recording.note());
        assertEquals("Breaking Benjamin", recording.releases().get(0).artist());
        assertEquals("g1", recording.releases().get(0).groupId());
        assertEquals(Map.of("post-grunge", 3), album.genres());
        assertEquals(Map.of("alternative metal", 12), album.artistGenres());
        assertEquals(List.of(1_100L), waits);
        assertEquals("Audiopile/0.1.0", opened.get(0).agent);
        assertTrue(URLDecoder.decode(opened.get(0).getURL().toString(), StandardCharsets.UTF_8)
                .contains("recording:\"Wa\\\"ter\" AND artist:(\"Breaking Benjamin\" OR \"Other\")"));
    }

    @Test public void aBusyServiceIsAskedAgainAndThenGivenUp() throws Exception {
        answers.add(503);
        answers.add(SEARCH);
        assertEquals(1, source.recordings("Water", List.of("Band")).size());
        assertEquals(List.of(7_000L), waits);

        answers.addAll(java.util.Collections.nCopies(20, 503));
        assertStops(Reason.BUSY);
    }

    @Test public void waitsDoNotGrowWhileTheServiceStaysBusy() throws Exception {
        retryAfter = "1";
        answers.addAll(java.util.Collections.nCopies(5, 503));
        answers.add(SEARCH);

        assertEquals(1, source.recordings("Water", List.of("Band")).size());

        assertEquals(java.util.Collections.nCopies(5, 1_100L), waits);
    }

    @Test public void aRefusalStopsAtOnceAndUnknownAlbumsReadAsEmpty() throws Exception {
        answers.add(403);
        assertStops(Reason.REFUSED);
        assertEquals(1, opened.size());

        answers.add(404);
        assertEquals(new Album("", Map.of(), Map.of()), source.album("gone"));
    }

    @Test public void lostConnectionsAndBrokenAnswersAreNamed() {
        answers.addAll(List.of(new IOException(), new IOException(), new IOException()));
        assertStops(Reason.OFFLINE);
        answers.add("<html>");
        assertStops(Reason.UNREADABLE);
    }

    private void assertStops(Reason reason) {
        assertEquals(reason, assertThrows(SourceUnavailableException.class,
                () -> source.recordings("Water", List.of("Band"))).reason());
    }

    /** Answers with a body, a status code or a connection failure. */
    private final class FakeConnection extends HttpURLConnection {
        private final Object answer;
        private String agent;

        FakeConnection(String url, Object answer) throws IOException {
            super(URI.create(url).toURL());
            this.answer = answer;
        }

        @Override public int getResponseCode() throws IOException {
            if (answer instanceof IOException failure) throw failure;
            return answer instanceof Integer status ? status : 200;
        }
        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(((String) answer).getBytes(StandardCharsets.UTF_8));
        }
        @Override public String getHeaderField(String name) { return name.equals("Retry-After") ? retryAfter : null; }
        @Override public void setRequestProperty(String name, String value) { if (name.equals("User-Agent")) agent = value; }
        @Override public void connect() {}
        @Override public void disconnect() {}
        @Override public boolean usingProxy() { return false; }
    }
}
