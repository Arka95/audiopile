package com.audiopile.app.data.storage;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;
import com.audiopile.app.data.catalog.CatalogStores;
import com.audiopile.app.data.model.PlaylistEntry;
import com.audiopile.app.importing.ImportWorkflow;
import com.audiopile.app.importing.PlaylistPublication;
import com.audiopile.app.importing.RemoteTrack;

import java.io.File;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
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

    @Override public String publish(CatalogPlaylist playlist, List<CatalogSong> songs) throws IOException {
        synchronized (playlistLock) {
            String name = files.playlistName(playlist.documentUri(), PlaylistPublication.filename(playlist.name()));
            M3uCodec codec = new M3uCodec();
            List<PlaylistEntry> previous = codec.read(new StringReader(files.readPlaylist(name)));
            List<PlaylistEntry> updated = PlaylistPublication.appendMissing(previous, songs);
            StringWriter output = new StringWriter();
            codec.write(output, updated);
            return files.writePlaylist(name, output.toString());
        }
    }

    @Override public void exportMetadata(CatalogStore store) throws IOException {
        index.reconcile(store);
        CatalogStores.exportPortable(store, files);
    }
}
