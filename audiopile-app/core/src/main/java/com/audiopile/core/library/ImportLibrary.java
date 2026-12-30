package com.audiopile.core.library;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.PlaylistPublication;
import com.audiopile.core.interfaces.AudioPaths;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.interfaces.IStateStore;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.PlaylistStores;
import com.audiopile.core.store.TrackBlacklist;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.util.List;
/**
 * Library-side implementation of {@link IImportLibrary}: commits downloaded audio, cover art, playlist files and
 * portable metadata to the one user-selected library root.
 *
 * <p>Combines the root (file storage), a {@link PortableAudioIndex} of audio already saved, the library-wide
 * {@link TrackBlacklist} (read once at construction) and the shared {@code playlistLock} that serializes
 * playlist and cover art file edits across concurrent import jobs. Audio index methods are synchronized on this
 * instance; playlist file work holds {@code playlistLock} instead. Blocking file I/O: call from worker threads.
 */
public final class ImportLibrary implements IImportLibrary {
    private final ILibraryRoot root;
    private final PortableAudioIndex index;
    private final Object playlistLock;
    private final TrackBlacklist blacklist;
    private final ImportMetrics metrics;
    private final IStateStore exportState;

    /**
     * Opens the library for one import run: reads the blacklist from the root's CSV files and loads the audio
     * index.
     *
     * @param playlistLock monitor shared by every job on this root, so playlist and cover art edits never interleave
     * @throws IOException if the blacklist is unreadable or invalid, or the index cannot be loaded
     */
    public ImportLibrary(ILibraryRoot root, IStateStore exportState, Object playlistLock, ImportMetrics metrics)
            throws IOException {
        this.root = root;
        this.exportState = exportState;
        this.playlistLock = playlistLock;
        this.metrics = metrics;
        blacklist = new TrackBlacklist(root.csvFiles().read(TrackBlacklist.FILE));
        index = new PortableAudioIndex(root);
    }

    @Override public boolean blacklisted(ProviderTrack track) {
        return blacklist.contains(track);
    }

    /** Looks the track up in the audio index, which matches by identity or title and artist, and returns the saved audio with its host-neutral path, or null if there is none. */
    @Override public synchronized ExistingAudio existing(ProviderTrack track) throws IOException {
        PortableAudioIndex.Cached cached = index.find(track);
        return cached == null ? null : new ExistingAudio(cached.youtubeUrl(), AudioPaths.of(cached.path()));
    }

    /**
     * Copies the downloaded file into the root (the commit point: once this returns the audio is safe), then
     * records it in the audio index. An index failure is swallowed because the audio is already committed; the
     * mandatory finalization step reconciles the index again.
     *
     * @return the path of the saved audio inside the root
     */
    @Override public synchronized String save(File file, ProviderTrack track, String url) throws IOException {
        String path = metrics.measureIo("audio_publish", () -> root.copyAudio(file));
        try {
            metrics.measureIo("tracker_checkpoint", () -> {
                index.remember(track, path, url);
                return null;
            });
        } catch (IOException ignored) {
            // Checkpoint the committed audio; mandatory finalization retries the portable audio index.
        }
        return path;
    }

    /**
     * Adds cover art to saved audio that has none, without replacing existing art or downloading the audio again.
     * Order: skip formats that cannot hold art, check for existing art under the playlist lock, fetch the picture
     * from the downloader outside the lock (slow), honour cancellation, then re-take the lock to write it. The
     * storage layer stages the tagged copy and safely replaces the same path only after tagging succeeds.
     */
    @Override public void enrichCoverArt(ExistingAudio audio, ProviderTrack track,
            IAudioDownloader downloader, ICancellation stop) throws Exception {
        if (!AudioMetadata.supportsCoverArt(audio.path())) return;
        synchronized (playlistLock) {
            try (InputStream input = root.openAudio(audio.path())) {
                if (AudioMetadata.readCoverArt(input, audio.path()).length > 0) return;
            }
        }
        byte[] coverArt = downloader.coverArt(track);
        if (coverArt == null) return;
        stop.check();
        synchronized (playlistLock) {
            root.addMissingCoverArt(audio.path(), coverArt, stop);
        }
    }

    /**
     * Finds the playlist file already saved for this playlist: first by its stored document location, then by
     * the file name derived from the playlist name. Returns its location, or an empty string if none exists.
     * Storage errors propagate rather than being treated as an absent playlist.
     */
    @Override public String existingPlaylist(StoredPlaylist playlist) throws IOException {
        synchronized (playlistLock) {
            return root.existingPlaylist(playlist.documentUri(), PlaylistPublication.filename(playlist.name()));
        }
    }

    /**
     * Publishes the playlist's M3U file under the playlist lock. An existing document is returned untouched, so
     * re-publishing never overwrites user edits; otherwise an M3U listing every track is rendered and written
     * through the root.
     *
     * @return the location of the playlist file
     */
    @Override public String publish(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException {
        synchronized (playlistLock) {
            String existing = existingPlaylist(playlist);
            if (!existing.isBlank()) return existing;
            String name = PlaylistPublication.filename(playlist.name());
            M3uCodec codec = new M3uCodec();
            List<PlaylistEntry> updated = PlaylistPublication.appendMissing(List.of(), tracks);
            StringWriter output = new StringWriter();
            codec.write(output, updated);
            return root.writePlaylist(name, output.toString());
        }
    }

    /**
     * Finalizes metadata: reconciles the audio index with the store (so checkpoints skipped during import are
     * recorded), then writes the portable CSV files unless the store already keeps them current.
     */
    @Override public void exportMetadata(IPlaylistStore store) throws IOException {
        // The index is guarded by this library's monitor; the shared playlist lock orders the export with other jobs.
        metrics.measureIo("tracker_reconcile", () -> {
            synchronized (playlistLock) {
                synchronized (this) {
                    index.reconcile(store);
                }
            }
            return null;
        });
        if (!store.writesPortableFiles()) {
            metrics.measureIo("store_export", () -> {
                PlaylistStores.exportPortable(store, root, exportState);
                return null;
            });
        }
    }
}
