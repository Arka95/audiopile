package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.function.IntConsumer;

/**
 * The app-side seams the recommended-song download still uses: where an Audio is found, downloaded and saved.
 *
 * <p>Playlist import no longer runs here; it runs in core's {@code PlaylistImportJob}. This holder remains only until
 * the recommendation download also moves to core, at which point it is deleted with {@code ImportLibrary} and
 * {@code NewPipeDownloader}.
 */
public final class ImportWorkflow {
    private ImportWorkflow() {}

    /** An Audio already saved in the library, identified by its YouTube watch URL and its library-relative path. */
    public record ExistingAudio(String youtubeUrl, String path) {}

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

    /** The library operations around a download: reuse lookup, saving the Audio, publishing and Store export. */
    public interface Library {
        default boolean blacklisted(RemoteTrack track) throws IOException { return false; }
        ExistingAudio existing(RemoteTrack track) throws IOException;
        String save(File file, RemoteTrack track, String youtubeUrl) throws IOException;
        String publish(CatalogPlaylist playlist, List<CatalogSong> songs) throws IOException;
        default String existingPlaylist(CatalogPlaylist playlist) throws IOException {
            return playlist.documentUri();
        }
        void exportMetadata(CatalogStore store) throws IOException;
        default void enrichArtwork(ExistingAudio audio, RemoteTrack track, Downloader downloader,
                SongRetryHandler.Cancellation stop) throws Exception {}
    }
}
