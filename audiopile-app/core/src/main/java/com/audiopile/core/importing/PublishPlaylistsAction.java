package com.audiopile.core.importing;

import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
/** Finalizes committed audio into portable playlists and exports metadata on every workflow outcome. */
final class PublishPlaylistsAction
        implements IImportAction<ImportStages.PublicationRequest, ImportStages.Published> {
    private final IPlaylistStore store;
    private final IImportLibrary library;
    private final ImportRun run;

    PublishPlaylistsAction(IPlaylistStore store, IImportLibrary library, ImportRun run) {
        this.store = store;
        this.library = library;
        this.run = run;
    }

    /** The published result plus the playlist whose last-synced time was persisted, if any. */
    private record Outcome(ImportStages.Published published, StoredPlaylist synced) {}

    /** Publishes, then always exports metadata; an export failure never hides a publication failure. */
    @Override public ImportStages.Published execute(ImportStages.PublicationRequest request) throws Exception {
        Outcome outcome;
        try {
            outcome = publish(request);
        } catch (Exception | Error failure) {
            try {
                exportMetadata();
            } catch (Exception | Error exportFailure) {
                failure.addSuppressed(exportFailure);
            }
            throw failure;
        }
        try {
            exportMetadata();
        } catch (Exception | Error failure) {
            if (outcome.synced() != null) {
                try {
                    store.putPlaylist(outcome.synced().withLastSyncedAt(request.playlist().orElseThrow().lastSyncedAt()));
                } catch (Exception | Error rollback) {
                    failure.addSuppressed(rollback);
                }
            }
            throw failure;
        }
        return outcome.published();
    }

    private void exportMetadata() throws Exception {
        run.metrics.measure("metadata_export", () -> {
            library.exportMetadata(store);
            return null;
        });
    }

    private Outcome publish(ImportStages.PublicationRequest request) throws Exception {
        StoredPlaylist synced = null;
        if (request.playlist().isEmpty()) return new Outcome(new ImportStages.Published(Optional.empty(), 0), null);
        StoredPlaylist playlist = request.playlist().get();
        Map<String, StoredTrack> snapshot = new LinkedHashMap<>();
        for (StoredTrack track : store.tracks(playlist.url())) snapshot.put(track.key(), track);
        snapshot.putAll(request.committedTracks());
        List<StoredTrack> tracks = new ArrayList<>(snapshot.values());
        run.progress("updating_playlists", playlist.name(), tracks.size(), "", 0);
        List<StoredTrack> pending = tracks.stream()
                .filter(track -> StoredTrack.DOWNLOADED.equals(track.status()) && !track.published()).toList();
        int published = 0;
        String existing = pending.isEmpty() ? "" : library.existingPlaylist(playlist);
        if (!pending.isEmpty() && playlist.documentUri().isBlank()) {
            StoredPlaylist source = playlist;
            String document = existing;
            if (document.isBlank()) {
                document = run.metrics.measure("playlist_publish", () -> library.publish(source, tracks));
            }
            playlist = playlist.withDocument(document);
            store.putPlaylist(playlist);
            for (StoredTrack track : pending) store.putTrack(track.markPublished());
            published = pending.size();
        }
        if (run.downloadsCompleted && run.failed.get() == 0) {
            synced = playlist.withLastSyncedAt(System.currentTimeMillis());
            store.putPlaylist(synced);
            playlist = synced;
        }
        return new Outcome(new ImportStages.Published(Optional.of(playlist), published), synced);
    }
}
