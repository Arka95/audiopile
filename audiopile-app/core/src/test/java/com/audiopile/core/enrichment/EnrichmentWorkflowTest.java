package com.audiopile.core.enrichment;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import com.audiopile.core.enrichment.EnrichmentReport.Outcome;
import com.audiopile.core.enrichment.SourceUnavailableException.Reason;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.IAudioEdit;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.metadata.AudioMetadataTest;
import com.audiopile.core.model.ProviderTrack;
import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A run fills real M4A files from a fake catalogue, keeps their own values and reports each outcome. */
public class EnrichmentWorkflowTest {
    private static final byte[] COVER = {(byte) 0xff, (byte) 0xd8, 5, (byte) 0xff, (byte) 0xd9};
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final ReentrantLock lock = new ReentrantLock();
    private final FakeSource source = new FakeSource();
    private ICancellation cancellation = () -> {};
    private ILibraryRoot root;

    /** A library root over the temporary folder that serves only the calls enrichment makes. */
    @Before public void createRoot() {
        root = (ILibraryRoot) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ILibraryRoot.class},
                (proxy, method, values) -> switch (method.getName()) {
                    case "openAudio" -> Files.newInputStream(new File(temp.getRoot(), (String) values[0]).toPath());
                    case "rewriteAudio" -> {
                        assertEquals(true, lock.isHeldByCurrentThread());
                        yield ((IAudioEdit) values[1]).apply(new File(temp.getRoot(), (String) values[0]));
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test public void blankDetailsAreFilledOnceAndLaterRunsNeedNoLookup() throws Exception {
        LibraryAudio water = audio("water.m4a", "Water", "");

        assertEquals(Map.of(Outcome.FILLED, 1), run(water, water).counts());

        AudioMetadata.Tags tags = tags("water.m4a");
        assertEquals(List.of("Saturate", "Breaking Benjamin", "Post-Grunge"),
                List.of(tags.album(), tags.albumArtist(), tags.genre()));
        try (var input = Files.newInputStream(new File(temp.getRoot(), "water.m4a").toPath())) {
            assertArrayEquals(COVER, AudioMetadata.readCoverArt(input, "water.m4a"));
        }
        int searches = source.searches;
        assertEquals(Map.of(Outcome.COMPLETE, 1), run(water).counts());
        assertEquals(searches, source.searches);
        assertFalse(lock.isLocked());
    }

    @Test public void anotherAlbumInTheFileKeepsItsCoverAndArtistBlank() throws Exception {
        assertEquals(1, run(audio("water.m4a", "Water", "My Collection")).count(Outcome.FILLED));

        AudioMetadata.Tags tags = tags("water.m4a");
        assertEquals(List.of("My Collection", "", "Post-Grunge"),
                List.of(tags.album(), tags.albumArtist(), tags.genre()));
        assertEquals(0, source.covers);
    }

    @Test public void withoutACoverSourceOnlyTheTextIsFilledAndAFileWithoutACoverIsComplete() throws Exception {
        LibraryAudio water = audio("water.m4a", "Water", "");

        assertEquals(1, run((ICoverArtSource) null, water).count(Outcome.FILLED));

        assertEquals("Saturate", tags("water.m4a").album());
        try (var input = Files.newInputStream(new File(temp.getRoot(), "water.m4a").toPath())) {
            assertEquals(0, AudioMetadata.readCoverArt(input, "water.m4a").length);
        }
        int searches = source.searches;
        assertEquals(1, run((ICoverArtSource) null, water).count(Outcome.COMPLETE));
        assertEquals(searches, source.searches);
    }

    @Test public void everyAudioGetsItsOwnOutcome() throws Exception {
        byte[] unknown = Files.readAllBytes(new File(temp.getRoot(), audio("other.m4a", "Other", "").path()).toPath());

        EnrichmentReport report = run(new LibraryAudio("sound.flac", "Water", "Breaking Benjamin"),
                new LibraryAudio("missing.m4a", "Water", "Breaking Benjamin"),
                new LibraryAudio("other.m4a", "Other", "Breaking Benjamin"));

        assertEquals(Map.of(Outcome.UNSUPPORTED, 1, Outcome.FAILED, 1, Outcome.NOT_FOUND, 1), report.counts());
        assertNull(report.stopped());
        assertArrayEquals(unknown, Files.readAllBytes(new File(temp.getRoot(), "other.m4a").toPath()));
    }

    @Test public void anUnavailableCatalogueEndsTheRunWithTheCountsSoFar() throws Exception {
        LibraryAudio first = audio("water.m4a", "Water", "");
        LibraryAudio second = audio("next.m4a", "Water", "");
        source.refuseAfter = 1;

        EnrichmentReport report = run(first, second);

        assertEquals(Reason.REFUSED, report.stopped());
        assertEquals(Map.of(Outcome.FILLED, 1), report.counts());
        assertEquals("", tags("next.m4a").album());
    }

    @Test public void cancellingWhileTheLibraryIsBusyLeavesTheFileAlone() throws Exception {
        LibraryAudio water = audio("water.m4a", "Water", "");
        source.onCover = () -> cancellation = () -> { throw new InterruptedException(); };

        assertThrows(InterruptedException.class, () -> run(water));

        assertEquals("", tags("water.m4a").album());
    }

    private EnrichmentReport run(LibraryAudio... audio) throws InterruptedException {
        return run(url -> {
            source.covers++;
            source.onCover.run();
            return COVER;
        }, audio);
    }

    private EnrichmentReport run(ICoverArtSource covers, LibraryAudio... audio) throws InterruptedException {
        ICancellation current = () -> cancellation.check();
        return new EnrichmentWorkflow(new EnrichAudioAction(root, lock, path -> 0, source, covers, current, new ImportMetrics("run")), current).run(List.of(audio), (done, total, item) -> {});
    }

    private LibraryAudio audio(String name, String title, String album) throws Exception {
        File file = new File(temp.getRoot(), name);
        Files.write(file.toPath(), AudioMetadataTest.m4a());
        AudioMetadata.write(file, new ProviderTrack("", title, "Breaking Benjamin", album, 0, -1, ""), "");
        return new LibraryAudio(name, title, "Breaking Benjamin");
    }

    private AudioMetadata.Tags tags(String name) throws Exception {
        try (var input = Files.newInputStream(new File(temp.getRoot(), name).toPath())) {
            return AudioMetadata.read(input, name);
        }
    }

    /** Knows one song, "Water", and can refuse after a number of searches. */
    private static final class FakeSource implements IMetadataSource {
        int searches;
        int covers;
        int refuseAfter = Integer.MAX_VALUE;
        Runnable onCover = () -> {};

        @Override public List<Recording> recordings(String title, List<String> artists)
                throws SourceUnavailableException {
            if (searches++ >= refuseAfter) throw new SourceUnavailableException(Reason.REFUSED, null);
            return List.of(new Recording("Water", "", 0, List.of("Breaking Benjamin"), List.of(new Release("Saturate",
                    "Official", "2002", "Breaking Benjamin", "g1", "Album", List.of()))));
        }
        @Override public Album album(String groupId) {
            return new Album("Breaking Benjamin", Map.of("post-grunge", 3), Map.of());
        }
        @Override public String coverArtUrl(String groupId) { return "https://covers/" + groupId; }
    }
}
