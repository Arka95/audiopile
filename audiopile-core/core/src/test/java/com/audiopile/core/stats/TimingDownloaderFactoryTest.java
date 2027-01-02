package com.audiopile.core.stats;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Test;

/** Download attempts are timed with their outcome, attempt number and error code; cancellation is not an attempt. */
public class TimingDownloaderFactoryTest {
    private static final ProviderTrack TRACK = new ProviderTrack("a", "Song", "Artist", "Album", 1, 60, "");

    @Test public void everyDownloadCallIsReportedWithItsAttemptNumberAndErrorCode() throws Exception {
        List<DownloadTiming> timings = new ArrayList<>();
        IAudioDownloader timed = open(timings, new String[] {"link-0"}, true);

        assertThrows(IllegalStateException.class, () -> timed.download(TRACK, "link-0", false));
        assertEquals(new File("a.mp3"), timed.download(TRACK, "link-1", false));

        assertEquals(2, timings.size());
        assertEquals(1, timings.get(0).sequence());
        assertEquals(DownloadTiming.Outcome.FAILED, timings.get(0).outcome());
        assertEquals(1, timings.get(0).attempts());
        assertEquals("IllegalStateException", timings.get(0).errorCode());
        assertEquals(2, timings.get(1).sequence());
        assertEquals(DownloadTiming.Outcome.DOWNLOADED, timings.get(1).outcome());
        assertEquals(2, timings.get(1).attempts());
        assertEquals("", timings.get(1).errorCode());
        assertTrue(timings.get(1).millis() >= 0);
    }

    @Test public void cancellationIsNotReportedAsAnAttempt() throws Exception {
        List<DownloadTiming> timings = new ArrayList<>();
        IAudioDownloader timed = open(timings, new String[0], false);

        assertThrows(InterruptedException.class, () -> timed.download(TRACK, "link-0", false));

        assertTrue(timings.isEmpty());
    }

    private static IAudioDownloader open(List<DownloadTiming> sink, String[] failing, boolean otherwiseSucceed)
            throws Exception {
        IAudioDownloader inner = new IAudioDownloader() {
            public String search(ProviderTrack track, int variant, Set<String> excluded) { return "link-" + variant; }
            public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
                if (!otherwiseSucceed) throw new InterruptedException();
                if (List.of(failing).contains(url)) throw new IllegalStateException("denied");
                return new File(track.trackId() + ".mp3");
            }
            public boolean quarantineInvalidSource() { return false; }
        };
        IAudioDownloaderFactory factory = new IAudioDownloaderFactory() {
            public IAudioDownloader open(ProviderTrack track, java.util.function.IntConsumer progress) { return inner; }
            public void cancel() {}
        };
        return new TimingDownloaderFactory(factory, sink::add, error -> error.getClass().getSimpleName())
                .open(TRACK, percent -> {});
    }
}
