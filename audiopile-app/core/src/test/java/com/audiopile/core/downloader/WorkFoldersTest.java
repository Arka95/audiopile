package com.audiopile.core.downloader;

import java.io.File;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
/** Checks which leftovers of an ended process are removed from a work directory. */
public class WorkFoldersTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long OLD = NOW - WorkFolders.ABANDONED_MILLIS - 1000;
    private static final String DOWNLOAD = "audiopile-0123456789abcdef-123e4567-e89b-12d3-a456-42661417400";
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void removesOnlyOldDownloadFolders() throws Exception {
        File oldDownload = folder(DOWNLOAD + "0", OLD);
        File oldCovers = folder("cover-art-123", OLD);
        File running = folder(DOWNLOAD + "1", NOW - 60_000);
        File unrelated = folder("audiopile-notes", OLD);

        WorkFolders.deleteAbandoned(temp.getRoot(), NOW);

        assertFalse(oldDownload.exists());
        assertFalse(oldCovers.exists());
        assertTrue(new File(running, "nested/partial.m4a").exists());
        assertTrue(new File(unrelated, "nested/partial.m4a").exists());
        WorkFolders.deleteAbandoned(new File(temp.getRoot(), "missing"), NOW);
    }

    private File folder(String name, long modified) throws Exception {
        File folder = temp.newFolder(name);
        File nested = new File(folder, "nested");
        assertTrue(nested.mkdir());
        Files.write(new File(nested, "partial.m4a").toPath(), new byte[]{1});
        assertTrue(folder.setLastModified(modified));
        return folder;
    }
}