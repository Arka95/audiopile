package com.audiopile.app.data.storage;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.catalog.CsvCatalogStore;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.importing.ImportWorkflow;
import com.audiopile.app.importing.PlaylistPublication;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.SongRetryHandler;
import com.audiopile.app.importing.audio.AudioMetadata;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.InputStream;
import java.util.List;

/** Commits downloads and portable metadata to the same user-selected Audiopile root. */
public final class ImportLibrary implements ImportWorkflow.Library {
    private final LibraryFiles files;
    private final PortableAudioIndex index;
    private final Object playlistLock;

    public ImportLibrary(LibraryFiles files, Object playlistLock) throws IOException {
        this.files = files;
        this.playlistLock = playlistLock;
        index = new PortableAudioIndex(files);
    }

    @Override public synchronized ImportWorkflow.ExistingAudio existing(RemoteTrack track) throws IOException {
        PortableAudioIndex.Cached cached = index.find(track);
        return cached == null ? null : new ImportWorkflow.ExistingAudio(
                cached.youtubeUrl(), "../" + files.directory("Music").getName() + "/" + cached.path());
    }

    @Override public synchronized String save(File file, RemoteTrack track, String url) throws IOException {
        String path = files.copyAudio(file);
        try {
            index.remember(track, path, url);
        } catch (IOException ignored) {
            // Checkpoint the committed audio; mandatory finalization retries the portable tracker.
        }
        return path;
    }

    /** Add a missing cover on sync without replacing existing artwork or downloading audio again.
     * The storage layer stages and safely replaces the same path after metadata tagging succeeds.
     */
    @Override public void enrichArtwork(ImportWorkflow.ExistingAudio audio, RemoteTrack track,
            ImportWorkflow.Downloader downloader, SongRetryHandler.Cancellation stop) throws Exception {
        if (!AudioMetadata.supportsArtwork(audio.path())) return;
        synchronized (playlistLock) {
            try (InputStream input = files.openAudio(audio.path())) {
                if (AudioMetadata.readArtwork(input, audio.path()).length > 0) return;
            }
        }
        byte[] cover = downloader.artwork(track);
        if (cover == null) return;
        stop.check();
        synchronized (playlistLock) {
            files.addMissingArtwork(audio.path(), cover, stop);
        }
    }

    @Override public String publish(CatalogPlaylist playlist, List<CatalogSong> songs) throws IOException {
        synchronized (playlistLock) {
            String name = files.playlistName(playlist.documentUri(), PlaylistPublication.filename(playlist.name()));
            M3uCodec codec = new M3uCodec();
            M3uCodec.Document previous = codec.readDocument(new StringReader(files.readPlaylist(name)));
            List<PlaylistEntry> updated = PlaylistPublication.appendMissing(previous.entries(), songs);
            StringWriter output = new StringWriter();
            codec.writeDocument(output, previous.withEntries(updated));
            return files.writePlaylist(name, output.toString());
        }
    }

    @Override public void exportMetadata(CatalogStore store) throws IOException {
        index.reconcile(store);
        if (!(store instanceof CsvCatalogStore)) CatalogStores.exportPortable(store, files);
    }
}
