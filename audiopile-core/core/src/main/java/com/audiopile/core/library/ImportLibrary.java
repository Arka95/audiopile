package com.audiopile.core.library;

import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.PlaylistPublication;
import com.audiopile.core.interfaces.AudioPaths;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.ILibraryRoot;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.ExistingAudio;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.TrackBlacklist;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.List;
/**
 * Library-side implementation of {@link IImportLibrary}: commits downloaded audio, cover art and playlist files
 * to the one user-selected library root.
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

    /**
     * Opens the library for one import run: reads the blacklist from the root's CSV files and loads the audio
     * index.
     *
     * @param playlistLock monitor shared by every job on this root, so playlist and cover art edits never interleave
     * @throws IOException if the blacklist is unreadable or invalid, or the index cannot be loaded
     */
    public ImportLibrary(ILibraryRoot root, Object playlistLock, ImportMetrics metrics)
            throws IOException {
        this.root = root;
        this.playlistLock = playlistLock;
        this.metrics = metrics;
        blacklist = new TrackBlacklist(root.csvFiles().read(TrackBlacklist.FILE));
        index = metrics.measureIo("audio_index_open", () -> new PortableAudioIndex(root));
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
     * Order: skip formats that cannot hold art, check for existing art (a read-only check, so it holds no lock),
     * fetch the picture from the downloader (slow), honour cancellation, then take the playlist lock to write it.
     * The storage layer stages the tagged copy and safely replaces the same path only after tagging succeeds.
     */
    @Override public void enrichCoverArt(ExistingAudio audio, ProviderTrack track,
            IAudioDownloader downloader, ICancellation stop) throws Exception {
        if (!AudioMetadata.supportsCoverArt(audio.path())) return;
        try (InputStream input = root.openAudio(audio.path())) {
            if (AudioMetadata.readCoverArt(input, audio.path()).length > 0) return;
        }
        byte[] coverArt = downloader.coverArt(track);
        if (coverArt == null) return;
        stop.check();
        synchronized (playlistLock) {
            root.rewriteAudio(audio.path(), copy -> AudioMetadata.addMissingCoverArt(copy, coverArt), stop);
        }
    }

    /** Adds the new tracks to the local playlist's file, found by name as {@code .m3u} or {@code .m3u8}, under the playlist lock. */
    @Override public boolean append(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException {
        String filename = PlaylistPublication.filename(playlist.localPlaylist());
        synchronized (playlistLock) {
            for (String name : List.of(filename, filename + "8")) {
                if (root.editPlaylist(name, text -> withNewTracks(text, tracks))) return true;
            }
            return false;
        }
    }

    /** Returns the M3U text with the new tracks at the end and everything else kept, or the same text when none is new. */
    private static String withNewTracks(String text, List<StoredTrack> tracks) throws IOException {
        M3uCodec codec = new M3uCodec();
        M3uCodec.Document document = codec.readDocument(new StringReader(text));
        List<PlaylistEntry> updated = PlaylistPublication.appendNew(document.entries(), tracks);
        if (updated.size() == document.entries().size()) return text;
        StringWriter output = new StringWriter();
        codec.writeDocument(output, document.withEntries(updated));
        return output.toString();
    }

    /**
     * Writes the local playlist's M3U file with every downloaded track under the playlist lock. If another import
     * created the file meanwhile, the new tracks are added to it instead, so neither import's songs are lost.
     */
    @Override public void publish(StoredPlaylist playlist, List<StoredTrack> tracks) throws IOException {
        synchronized (playlistLock) {
            if (append(playlist, tracks)) return;
            StringWriter output = new StringWriter();
            new M3uCodec().write(output, PlaylistPublication.allDownloaded(tracks));
            root.writePlaylist(PlaylistPublication.filename(playlist.localPlaylist()), output.toString());
        }
    }

    /**
     * Finalizes the library: reconciles the audio index with the Store so checkpoints skipped during import are
     * recorded. The CSV Store keeps its files current itself, so nothing else needs writing.
     */
    @Override public void reconcileAudioIndex(IPlaylistStore store) throws IOException {
        // The index is guarded by this library's monitor; the shared playlist lock orders the work with other jobs.
        metrics.measureIo("tracker_reconcile", () -> {
            synchronized (playlistLock) {
                synchronized (this) {
                    index.reconcile(store);
                }
            }
            return null;
        });
    }
}
