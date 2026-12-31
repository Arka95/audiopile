package com.audiopile.core.importing;

import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IAudioDownloaderFactory;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Single-Track download: copying the finished file out, the shared retry rules (403, sign-in, invalid Audio) and cancellation. */
public class SingleTrackDownloadTest {
    private static final ProviderTrack TRACK = new ProviderTrack("youtube:61", "Song", "Artist", "", 0, 100, "");
    private static final String FIRST = "https://www.youtube.com/watch?v=aaaaaaaaaaa";
    private static final String SECOND = "https://www.youtube.com/watch?v=bbbbbbbbbbb";
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    /** Scripted downloader: fails the downloads listed in {@code failures} in order, then succeeds; records every call. */
    private final class FakeDownloader implements IAudioDownloader {
        final List<Exception> failures = new ArrayList<>();
        final List<String> calls = new ArrayList<>();
        final List<Boolean> freshFlags = new ArrayList<>();
        boolean closed;
        boolean quarantine;

        @Override public String search(ProviderTrack track, int variant, Set<String> excluded) {
            calls.add("search:" + variant + ":" + excluded.size());
            return variant == 0 ? FIRST : SECOND;
        }

        @Override public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
            calls.add("download:" + url.substring(url.length() - 11));
            freshFlags.add(fresh);
            if (!failures.isEmpty()) throw failures.remove(0);
            File file = new File(temp.getRoot(), "work/Song.m4a");
            Files.createDirectories(file.getParentFile().toPath());
            Files.write(file.toPath(), "audio".getBytes(StandardCharsets.UTF_8));
            return file;
        }

        @Override public boolean quarantineInvalidSource() {
            calls.add("quarantine");
            return quarantine;
        }

        @Override public void close() { closed = true; }
    }

    private SingleTrackDownload download(FakeDownloader downloader, ICancellation stop) {
        IAudioDownloaderFactory factory = (track, percent) -> downloader;
        return new SingleTrackDownload(factory, stop, new DownloadRetryHandler(delay -> {}));
    }

    @Test public void copiesTheFinishedFileIntoTheTargetFolderBeforeTheDownloaderCloses() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        File result = download(downloader, () -> {}).download(TRACK, FIRST, new File(temp.getRoot(), "out"), p -> {});
        assertEquals(new File(temp.getRoot(), "out/Song.m4a"), result);
        assertEquals("audio", Files.readString(result.toPath()));
        assertTrue(downloader.closed);
        assertEquals(List.of("download:aaaaaaaaaaa"), downloader.calls);
    }

    @Test public void searchesTheSourceWhenNoUrlIsGiven() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        download(downloader, () -> {}).download(TRACK, "", temp.newFolder("out"), p -> {});
        assertEquals(List.of("search:0:0", "download:aaaaaaaaaaa"), downloader.calls);
    }

    @Test public void aRefusedStreamLinkIsRetriedOnceForTheSameVideoThenAnotherVideoIsSearched() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        downloader.failures.add(new ImportFailure(ImportFailure.Code.ACCESS_DENIED, 403, "Denied"));
        downloader.failures.add(new ImportFailure(ImportFailure.Code.ACCESS_DENIED, 403, "Denied"));
        File result = download(downloader, () -> {}).download(TRACK, FIRST, temp.newFolder("out"), p -> {});
        assertTrue(result.isFile());
        assertEquals(List.of("download:aaaaaaaaaaa", "download:aaaaaaaaaaa", "search:1:1", "download:bbbbbbbbbbb"),
                downloader.calls);
    }

    @Test public void theReturnedSourceIsTheOneThatDeliveredTheAudio() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        downloader.failures.add(new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, 401, "Sign in"));
        SingleTrackDownload.Download result = download(downloader, () -> {})
                .downloadWithSource(TRACK, "", temp.newFolder("out"), p -> {});
        assertEquals(SECOND, result.sourceUrl());
        assertTrue(result.file().isFile());
    }

    @Test public void signInDemandExcludesTheVideoAndSearchesAnotherOne() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        downloader.failures.add(new ImportFailure(ImportFailure.Code.AUTH_REQUIRED, 401, "Sign in"));
        download(downloader, () -> {}).download(TRACK, FIRST, temp.newFolder("out"), p -> {});
        assertEquals(List.of("download:aaaaaaaaaaa", "search:1:1", "download:bbbbbbbbbbb"), downloader.calls);
    }

    @Test public void invalidAudioIsQuarantinedAndDownloadedFresh() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        downloader.quarantine = true;
        downloader.failures.add(new ImportFailure(ImportFailure.Code.INVALID_SOURCE, -1, "Invalid"));
        download(downloader, () -> {}).download(TRACK, FIRST, temp.newFolder("out"), p -> {});
        assertEquals(List.of(false, true), downloader.freshFlags);
    }

    @Test public void terminalFailuresAndAnExhaustedBudgetThrowTheClassifiedFailure() throws Exception {
        FakeDownloader terminal = new FakeDownloader();
        terminal.failures.add(new ImportFailure(ImportFailure.Code.RATE_LIMITED, 429, "Slow down"));
        ImportFailure rateLimited = assertThrows(ImportFailure.class,
                () -> download(terminal, () -> {}).download(TRACK, FIRST, temp.newFolder("a"), p -> {}));
        assertEquals(ImportFailure.Code.RATE_LIMITED, rateLimited.code());
        assertEquals(1, terminal.calls.size());
        assertTrue(terminal.closed);

        FakeDownloader flaky = new FakeDownloader();
        for (int index = 0; index < 5; index++) flaky.failures.add(new java.net.SocketTimeoutException());
        ImportFailure transientFailure = assertThrows(ImportFailure.class,
                () -> download(flaky, () -> {}).download(TRACK, FIRST, temp.newFolder("b"), p -> {}));
        assertEquals(ImportFailure.Code.TRANSIENT, transientFailure.code());
        assertEquals(DownloadRetryHandler.MAX_ATTEMPTS, flaky.calls.size());
    }

    @Test public void cancellationPropagatesWithoutRetryAndStillClosesTheDownloader() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        downloader.failures.add(new InterruptedException());
        assertThrows(InterruptedException.class,
                () -> download(downloader, () -> {}).download(TRACK, FIRST, temp.newFolder("out"), p -> {}));
        assertEquals(1, downloader.calls.size());
        assertTrue(downloader.closed);
    }

    @Test public void aFailedCopyIsClassifiedAsStorageAndNotRetriedBlindly() throws Exception {
        FakeDownloader downloader = new FakeDownloader();
        File blocker = temp.newFile("not-a-folder");
        ImportFailure failure = assertThrows(ImportFailure.class,
                () -> download(downloader, () -> {}).download(TRACK, FIRST, blocker, p -> {}));
        assertEquals(ImportFailure.Code.STORAGE, failure.code());
        assertEquals(1, downloader.calls.size());
    }
}
