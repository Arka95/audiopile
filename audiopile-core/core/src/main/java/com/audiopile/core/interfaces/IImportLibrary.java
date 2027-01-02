package com.audiopile.core.interfaces;

import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * The library side of an import: stores audio, publishes playlists and exports portable metadata.
 *
 * <p>Implemented by {@code ImportLibrary} in core over an {@link ILibraryRoot}. The import workflow calls it
 * from several download workers at once, so implementations must be thread-safe and must serialize
 * changes to shared files (the playlist documents and the portable audio index). All methods block on
 * file I/O. Audio paths are in the {@link AudioPaths} form.
 */
public interface IImportLibrary {
    /**
     * Whether the user removed this track from the library on purpose, so imports must skip it.
     *
     * @return true when the track is on the blacklist; the default says no track is blacklisted
     */
    default boolean blacklisted(ProviderTrack track) throws IOException { return false; }

    /**
     * Looks for audio of this track that is already in the library, to avoid downloading it again.
     *
     * @return the source URL and audio path of the file, or {@code null} when none is found
     */
    ExistingAudio existing(ProviderTrack track) throws IOException;

    /**
     * Commits a finished download: copies it into the library and remembers which track it belongs to.
     * The copy is the commit point; if only the bookkeeping fails, the audio stays saved and the record is retried later.
     *
     * @param file the finished download, which the caller still owns and may delete afterwards
     * @param youtubeUrl the source URL the audio came from (saved name of the source column)
     * @return the audio path of the stored copy
     */
    String save(File file, ProviderTrack track, String youtubeUrl) throws IOException;

    /**
     * Writes the playlist's M3U document with the given downloaded tracks, published before or not. When the
     * local playlist already exists, only the missing tracks are added, as {@link #append} does.
     */
    void publish(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException;

    /**
     * Adds the downloaded, not yet published tracks to the end of the local playlist this remote playlist belongs to.
     * A song already in it, even as another file, is not added again.
     *
     * @return whether the local playlist exists
     * @throws IOException if the library is unavailable or the playlist cannot be read or written
     */
    boolean append(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException;

    /**
     * Brings the audio index in step with the Store at the end of an import, so Audio committed while its index
     * checkpoint was skipped is recorded. The CSV Store already writes its files on every change.
     */
    void reconcileAudioIndex(IPlaylistStore store) throws IOException;

    /**
     * Adds cover art to audio that already exists in the library when it has none, without downloading the audio again.
     * The default does nothing.
     *
     * @param downloader supplies the cover art picture for the track
     * @param stop checked between steps so a cancel stops the work before the file is replaced
     */
    default void enrichCoverArt(ExistingAudio audio, ProviderTrack track, IAudioDownloader downloader,
            ICancellation stop) throws Exception {}
}
