package com.audiopile.core.library;

import com.audiopile.core.interfaces.Cancellation;
import com.audiopile.core.importing.DownloadRetryHandler;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.importing.ImportWorkflow;
import com.audiopile.core.importing.PlaylistPublication;
import com.audiopile.core.interfaces.LibraryRoot;
import com.audiopile.core.interfaces.StateStore;
import com.audiopile.core.metadata.AudioMetadata;
import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import com.audiopile.core.store.CsvPlaylistStore;
import com.audiopile.core.store.PlaylistStore;
import com.audiopile.core.store.PlaylistStores;
import com.audiopile.core.store.TrackBlacklist;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.util.List;
/** Commits downloads and portable metadata to the same user-selected Audiopile root. */
public final class ImportLibrary implements ImportWorkflow.Library {
    private final LibraryRoot root;
    private final PortableAudioIndex index;
    private final Object playlistLock;
    private final TrackBlacklist blacklist;
    private final ImportMetrics metrics;
    private final StateStore exportState;

    public ImportLibrary(LibraryRoot root, StateStore exportState, Object playlistLock, ImportMetrics metrics)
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

    @Override public synchronized ImportWorkflow.ExistingAudio existing(ProviderTrack track) throws IOException {
        PortableAudioIndex.Cached cached = index.find(track);
        return cached == null ? null : new ImportWorkflow.ExistingAudio(
                cached.youtubeUrl(), "../" + LibraryRoot.MUSIC + "/" + cached.path());
    }

    @Override public synchronized String save(File file, ProviderTrack track, String url) throws IOException {
        String path = metrics.measureIo("audio_publish", () -> root.copyAudio(file));
        try {
            metrics.measureIo("tracker_checkpoint", () -> {
                index.remember(track, path, url);
                return null;
            });
        } catch (IOException ignored) {
            // Checkpoint the committed audio; mandatory finalization retries the portable tracker.
        }
        return path;
    }

    /** Add a missing cover on sync without replacing existing cover art or downloading audio again.
     * The storage layer stages and safely replaces the same path after metadata tagging succeeds.
     */
    @Override public void enrichCoverArt(ImportWorkflow.ExistingAudio audio, ProviderTrack track,
            ImportWorkflow.Downloader downloader, Cancellation stop) throws Exception {
        if (!AudioMetadata.supportsCoverArt(audio.path())) return;
        synchronized (playlistLock) {
            try (InputStream input = root.openAudio(audio.path())) {
                if (AudioMetadata.readCoverArt(input, audio.path()).length > 0) return;
            }
        }
        byte[] cover = downloader.coverArt(track);
        if (cover == null) return;
        stop.check();
        synchronized (playlistLock) {
            root.addMissingCoverArt(audio.path(), cover, stop);
        }
    }

    /** Recover the saved document or same-name snapshot before publishing.
     * Storage errors propagate rather than being treated as an absent playlist.
     */
    @Override public String existingPlaylist(StoredPlaylist playlist) throws IOException {
        synchronized (playlistLock) {
            return root.existingPlaylist(playlist.documentUri(), PlaylistPublication.filename(playlist.name()));
        }
    }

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

    @Override public void exportMetadata(PlaylistStore store) throws IOException {
        metrics.measureIo("tracker_reconcile", () -> {
            index.reconcile(store);
            return null;
        });
        if (!(store instanceof CsvPlaylistStore)) {
            metrics.measureIo("store_export", () -> {
                PlaylistStores.exportPortable(store, root, exportState);
                return null;
            });
        }
    }
}
