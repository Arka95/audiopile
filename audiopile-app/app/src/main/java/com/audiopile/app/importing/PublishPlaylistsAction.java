package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Finalizes committed audio into portable playlists and exports metadata on every workflow outcome. */
final class PublishPlaylistsAction
        implements ImportAction<ImportContracts.PublicationRequest, ImportContracts.Published> {
    private final CatalogStore store;
    private final ImportWorkflow.Library library;
    private final ImportRun run;

    PublishPlaylistsAction(CatalogStore store, ImportWorkflow.Library library, ImportRun run) {
        this.store = store;
        this.library = library;
        this.run = run;
    }

    @Override public ImportContracts.Published execute(ImportContracts.PublicationRequest request) throws Exception {
        CatalogPlaylist synced = null;
        try {
            if (request.playlist().isEmpty()) return new ImportContracts.Published(Optional.empty(), 0);
            CatalogPlaylist playlist = request.playlist().get();
            Map<String, CatalogSong> snapshot = new LinkedHashMap<>();
            for (CatalogSong song : store.songs(playlist.url())) snapshot.put(song.key(), song);
            snapshot.putAll(request.committedSongs());
            List<CatalogSong> songs = new ArrayList<>(snapshot.values());
            run.progress("updating_playlists", playlist.name(), songs.size(), "", 0);
            List<CatalogSong> pending = songs.stream()
                    .filter(song -> CatalogSong.DOWNLOADED.equals(song.status()) && !song.published()).toList();
            int published = 0;
            String existing = pending.isEmpty() ? "" : library.existingPlaylist(playlist);
            if (!pending.isEmpty() && playlist.documentUri().isBlank()) {
                CatalogPlaylist source = playlist;
                String document = existing;
                if (document.isBlank()) {
                    document = run.metrics.measure("playlist_publish", () -> library.publish(source, songs));
                }
                playlist = playlist.withDocument(document);
                store.putPlaylist(playlist);
                for (CatalogSong song : pending) store.putSong(song.markPublished());
                published = pending.size();
            }
            if (run.downloadsCompleted && run.failed.get() == 0) {
                synced = playlist.withLastSyncedAt(System.currentTimeMillis());
                store.putPlaylist(synced);
                playlist = synced;
            }
            return new ImportContracts.Published(Optional.of(playlist), published);
        } finally {
            try {
                run.metrics.measure("metadata_export", () -> {
                    library.exportMetadata(store);
                    return null;
                });
            } catch (Exception | Error failure) {
                if (synced != null) {
                    try {
                        store.putPlaylist(synced.withLastSyncedAt(request.playlist().orElseThrow().lastSyncedAt()));
                    } catch (Exception | Error rollback) {
                        failure.addSuppressed(rollback);
                    }
                }
                throw failure;
            }
        }
    }
}
