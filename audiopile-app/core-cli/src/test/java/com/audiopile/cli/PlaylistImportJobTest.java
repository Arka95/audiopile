package com.audiopile.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.RemoteStoreRefresh;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.model.PlaylistLink;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.store.CsvPlaylistStore;
import com.audiopile.core.store.PlaylistStores;
import com.audiopile.core.store.StoreHost;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
/** The import facade rejects bad input before any network access. */
public class PlaylistImportJobTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void unsupportedUrlFailsAsInvalidInput() throws Exception {
        Path base = folder.getRoot().toPath();
        PlaylistImportJob.Host host = new PlaylistImportJob.Host(
                new DirectoryLibraryRoot(base.resolve("library")), new JdbcStoreDatabases(base.resolve("databases")),
                new FileStateStore(base.resolve("state.properties")), PlaylistImportJob.Host.NO_BROWSER,
                folder.newFolder("work"));
        PlaylistImportJob job = new PlaylistImportJob(host, new PlaylistImportJob.Options(
                PlaylistStores.Backend.CSV, new AudioSettings(AudioFormat.M4A, 192, false), 1, false));

        Exception failure = assertThrows(Exception.class,
                () -> job.run("https://example.com/not-a-playlist", () -> {}, progress -> {}, event -> {}));

        assertEquals(ImportFailure.Code.INVALID_INPUT, ImportFailure.classify(failure).code());
    }

    @Test public void hostRequiresABrowserFactory() throws Exception {
        assertThrows(NullPointerException.class,
                () -> new PlaylistImportJob.Host(null, null, null, null, folder.getRoot()));
    }

    @Test public void hostWithoutBrowserFailsWhenOneIsOpened() {
        ImportFailure failure = assertThrows(ImportFailure.class,
                () -> PlaylistImportJob.Host.NO_BROWSER.open(address -> true));

        assertEquals(ImportFailure.Code.INVALID_INPUT, failure.code());
    }

    @Test public void remoteRefreshCountsPlaylistsItCannotReadWithoutTouchingTheNetwork() throws Exception {
        PlaylistImportJob.Host host = host(folder.getRoot().toPath());
        try (IPlaylistStore store = PlaylistStores.open(
                new StoreHost(host.root(), host.databases(), host.state()), PlaylistStores.Backend.CSV)) {
            store.putPlaylist(new StoredPlaylist("https://example.com/unsupported", "Unsupported", "", false, -1, 0));
        }

        RemoteStoreRefresh.Report report = job(host, PlaylistStores.Backend.CSV)
                .refreshRemote(() -> {}, new ImportMetrics("test"));

        assertEquals(new RemoteStoreRefresh.Report(0, 0, 1), report);
    }

    @Test public void remoteRefreshReportsAnInvalidDriveStoreBeforeReadingAnyPlaylist() throws Exception {
        PlaylistImportJob.Host host = host(folder.getRoot().toPath());
        host.root().csvFiles().write(CsvPlaylistStore.PLAYLIST_FILE, "playlist_name,playlist_url\nRemote,source\n");
        host.root().csvFiles().write(CsvPlaylistStore.TRACK_FILE, "song_title,playlist_url\nTrack,\n");

        ImportFailure failure = assertThrows(ImportFailure.class, () -> job(host, PlaylistStores.Backend.SQLITE)
                .refreshRemote(() -> {}, new ImportMetrics("test")));

        assertEquals(ImportFailure.Code.DRIVE_STORE_INVALID, failure.code());
    }

    @Test public void linkRegistryNormalizesSupportedLinksAndSkipsUnrelatedOnes() {
        List<PlaylistLink> links = PlaylistImportJob.linkRegistry().fromText(List.of(
                "Listen https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=share and https://example.com/other"));

        assertEquals(List.of(new PlaylistLink("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M")), links);
    }

    private PlaylistImportJob.Host host(Path base) throws IOException {
        return new PlaylistImportJob.Host(
                new DirectoryLibraryRoot(base.resolve("library")), new JdbcStoreDatabases(base.resolve("databases")),
                new FileStateStore(base.resolve("state.properties")), PlaylistImportJob.Host.NO_BROWSER,
                folder.newFolder("work"));
    }

    private static PlaylistImportJob job(PlaylistImportJob.Host host, PlaylistStores.Backend backend) {
        return new PlaylistImportJob(host, new PlaylistImportJob.Options(
                backend, new AudioSettings(AudioFormat.M4A, 192, false), 1, false));
    }
}
