package com.audiopile.core.importing.providers.youtube;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.ProviderPlaylist;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static org.junit.Assert.*;
/** Offline link validation and typed NewPipe metadata adaptation, without SDK/network execution. */
public class YouTubePlaylistImporterTest {
    static final String ID = "PL5dCVHASbhlwRX3zJdl20Q5MHEpnfayEO";
    public static final String URL = "https://www.youtube.com/playlist?list=" + ID;
    public static final String MUSIC_URL = "https://music.youtube.com/playlist?list=" + ID;
    public static final String FIRST = "abcdefghijk";

    @Test public void normalizesMusicAndPlaylistContextLinksWithoutChangingIdCase() {
        for (String link : List.of(MUSIC_URL + "&si=share", URL, "https://youtube.com/playlist/?list=" + ID,
                "https://m.youtube.com/watch?v=abcdefghijk&list=" + ID, "https://youtu.be/abcdefghijk?list=" + ID)) {
            assertEquals(URL, YouTubeLinks.canonical(link));
        }
        for (String invalid : List.of("https://music.youtube.com", "https://music.youtube.com/",
                "https://www.youtube.com/watch?v=abcdefghijk", "https://youtu.be/abcdefghijk",
                "https://www.youtube.com/playlist?list=", URL + "&list=other", URL + "%26other",
                URL.replace("https:", "http:"), URL.replace(".com", ".com.evil.example"),
                URL.replace(".com", ".com:8443"), URL.replace("www.", "user@www."),
                "https://www.youtube.com/playlist?note=ignored%26list%3D" + ID)) {
            assertThrows(invalid, IllegalArgumentException.class, () -> YouTubeLinks.canonical(invalid));
        }
    }

    @Test public void cancellationBeforeAndDuringMetadataReadingPropagates() {
        AtomicInteger reads = new AtomicInteger();
        AtomicBoolean stopped = new AtomicBoolean(true);
        var importer = new YouTubePlaylistImporter((playlist, stop) -> {
            assertEquals(URL, playlist.url());
            reads.incrementAndGet();
            stopped.set(true);
            return new ProviderPlaylist(playlist, "Test playlist", List.of(), true, 0);
        });
        ICancellation cancellation = () -> { if (stopped.get()) throw new InterruptedException(); };
        assertThrows(InterruptedException.class, () -> importer.importPlaylist(new PlaylistLink(MUSIC_URL), cancellation));
        assertEquals(0, reads.get());
        stopped.set(false);
        assertThrows(InterruptedException.class, () -> importer.importPlaylist(new PlaylistLink(MUSIC_URL), cancellation));
        assertEquals(1, reads.get());
    }
}
