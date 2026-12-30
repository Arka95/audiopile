package com.audiopile.app.importing;

import java.io.File;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * The app-side seams the recommended-song download still uses: how an Audio is found and downloaded.
 *
 * <p>Playlist import no longer runs here; it runs in core's {@code PlaylistImportJob}, and the recommended Audio is
 * saved through core's {@code ImportLibrary}. This holder remains only until the recommendation download also moves
 * to core, at which point it is deleted with {@code NewPipeDownloader}.
 */
public final class ImportWorkflow {
    private ImportWorkflow() {}

    /** Finds and downloads the Audio for one Track; one instance serves one Track and is closed after it. */
    public interface Downloader extends AutoCloseable {
        String search(RemoteTrack track, int variant, Set<String> excluded) throws Exception;
        File download(RemoteTrack track, String url, boolean fresh) throws Exception;
        boolean quarantineInvalidSource() throws Exception;
        default boolean artworkEnabled() { return false; }
        default byte[] artwork(RemoteTrack track) throws Exception { return null; }
        @Override default void close() throws Exception {}
    }

    /** Opens one {@link Downloader} per Track and can cancel every downloader it has opened. */
    public interface DownloaderFactory {
        Downloader open(RemoteTrack track, IntConsumer percent) throws Exception;
        default void cancel() {}
        default boolean ownsChildren() { return true; }
    }
}
