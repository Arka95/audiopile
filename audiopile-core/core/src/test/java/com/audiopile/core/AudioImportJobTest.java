package com.audiopile.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.audiopile.core.importing.IPlaylistImporter;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.LinkType;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.Provider;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.SharedLink;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** One shared audio link: reuse of audio already in the library, download with its real source, and rejected links. */
public class AudioImportJobTest {
    private static final String AUDIO = "https://open.spotify.com/track/0ofHAoxe9vBkTCp2UQIavz";
    private static final String VIDEO = "https://www.youtube.com/watch?v=aaaaaaaaaaa";
    private static final ProviderTrack TRACK = new ProviderTrack("spotify:1", "Title", "Artist", "", 1, 100, AUDIO);
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final List<String> events = new ArrayList<>();
    private ExistingAudio existing;
    private boolean failDownload;
    private boolean coverArtEnabled;
    private boolean failCoverArt;

    @Test public void audioAlreadyInTheLibraryIsReusedWithoutADownload() throws Exception {
        existing = new ExistingAudio(VIDEO, "../Music/A/Title.m4a");
        AudioImportJob.Result result = run(AUDIO);
        assertEquals("../Music/A/Title.m4a", result.path());
        assertTrue(result.reused());
        assertEquals(List.of("found:Title"), events);
    }

    @Test public void reusedAudioGetsItsMissingCoverAndACoverFailureKeepsTheAudio() throws Exception {
        existing = new ExistingAudio(VIDEO, "../Music/A/Title.m4a");
        coverArtEnabled = true;
        assertTrue(run(AUDIO).reused());
        failCoverArt = true;
        assertTrue(run(AUDIO).reused());
        assertEquals(List.of("found:Title", "cover:../Music/A/Title.m4a", "found:Title", "cover:../Music/A/Title.m4a"), events);
    }

    @Test public void newAudioIsSavedWithTheVideoItCameFromAndItsWorkFolderIsRemoved() throws Exception {
        AudioImportJob.Result result = run(AUDIO);
        assertFalse(result.reused());
        assertEquals("../Music/Title.m4a", result.path());
        assertEquals(List.of("found:Title", "download", "save:" + VIDEO), events);
        assertEquals(0, new File(temp.getRoot(), "staging").list().length);
    }

    @Test public void aFailedDownloadSavesNothingAndRemovesItsWorkFolder() throws Exception {
        failDownload = true;
        assertEquals(ImportFailure.Code.RATE_LIMITED,
                assertThrows(ImportFailure.class, () -> run(AUDIO)).code());
        assertEquals(List.of("found:Title", "download"), events);
        assertEquals(0, new File(temp.getRoot(), "staging").list().length);
    }

    @Test public void aPlaylistLinkIsRejectedBeforeAnythingIsRead() {
        assertEquals(ImportFailure.Code.INVALID_INPUT, assertThrows(ImportFailure.class,
                () -> run("https://open.spotify.com/playlist/37i9dQZF1DWXRqgorJj26U")).code());
        assertEquals(List.of(), events);
    }

    /** Runs the job with fakes that record each step in {@code events}. */
    private AudioImportJob.Result run(String url) throws Exception {
        File staging = new File(temp.getRoot(), "staging");
        Files.createDirectories(staging.toPath());
        RunWiring.IFactory wiring = (cancellation, metrics) -> new RunWiring(
                new CsvPlaylistStore(new MultiPlaylistJobScenarios.MemoryFiles()), new Importer(),
                (track, percent) -> new Downloader(), new Library(), () -> {});
        return new AudioImportJob(wiring, staging).run(url, () -> {},
                track -> events.add("found:" + track.title()), percent -> {}, new ImportMetrics("run"));
    }

    private static final class Importer implements IPlaylistImporter {
        @Override public ProviderPlaylist importPlaylist(PlaylistLink playlist, ICancellation cancellation) {
            throw new AssertionError("No playlist may be read.");
        }
        @Override public SharedLink classify(String url) {
            return new SharedLink(url, Provider.SPOTIFY, url.contains("/track/") ? LinkType.AUDIO : LinkType.PLAYLIST);
        }
        @Override public ProviderTrack importAudio(SharedLink audio, ICancellation cancellation) { return TRACK; }
    }

    private final class Downloader implements IAudioDownloader {
        @Override public String search(ProviderTrack track, int variant, Set<String> excluded) { return VIDEO; }
        @Override public File download(ProviderTrack track, String url, boolean fresh) throws Exception {
            events.add("download");
            if (failDownload) throw new ImportFailure(ImportFailure.Code.RATE_LIMITED, 429, "Slow down");
            File file = new File(temp.getRoot(), "Title.m4a");
            Files.writeString(file.toPath(), "audio");
            return file;
        }
        @Override public boolean quarantineInvalidSource() { return false; }
        @Override public boolean coverArtEnabled() { return coverArtEnabled; }
    }

    private final class Library implements IImportLibrary {
        @Override public ExistingAudio existing(ProviderTrack track) { return existing; }
        @Override public String save(File file, ProviderTrack track, String youtubeUrl) {
            assertTrue(file.isFile());
            events.add("save:" + youtubeUrl);
            return "../Music/" + file.getName();
        }
        @Override public void enrichCoverArt(ExistingAudio audio, ProviderTrack track, IAudioDownloader downloader,
                ICancellation stop) throws java.io.IOException {
            events.add("cover:" + audio.path());
            if (failCoverArt) throw new java.io.IOException("No cover");
        }
        @Override public void publish(StoredPlaylist playlist, List<StoredTrack> tracks) {
            throw new AssertionError("One audio publishes no playlist.");
        }
        @Override public boolean append(StoredPlaylist playlist, List<StoredTrack> tracks) {
            throw new AssertionError("One audio changes no playlist.");
        }
        @Override public void reconcileAudioIndex(IPlaylistStore store) {}
    }
}
