package com.audiopile.cli;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.audiopile.core.PlaylistImportJob;
import com.audiopile.core.importing.ImportFailure;
import com.audiopile.core.model.AudioFormat;
import com.audiopile.core.model.AudioSettings;
import com.audiopile.core.store.PlaylistStores;
import java.io.IOException;
import java.nio.file.Path;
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
}
