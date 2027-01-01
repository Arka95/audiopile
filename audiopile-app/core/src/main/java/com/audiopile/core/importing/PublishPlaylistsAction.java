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
/**
 * Workflow step 3 (always runs, even after a failure or cancellation): reads a
 * {@code PublicationRequest} (the prepared playlist plus the Tracks committed in this run), writes
 * the downloaded Tracks into the portable playlist document, marks them published, stamps the sync
 * time when the whole run succeeded, and reconciles the audio index with the Store. It returns a {@code Published}
 * result as the final output of the workflow.
 */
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

    /**
     * Publishes, then always reconciles the audio index, so it reflects whatever was committed.
     * If publishing fails, the reconcile is still attempted and its failure is only suppressed on the
     * original one. If the reconcile fails after a sync-time stamp was written, the stamp is rolled back
     * to the previous value so a playlist is never marked synced without its index reconciled.
     */
    @Override public ImportStages.Published execute(ImportStages.PublicationRequest request) throws Exception {
        Outcome outcome;
        try {
            outcome = publish(request);
        } catch (Exception | Error failure) {
            try {
                reconcileAudioIndex();
            } catch (Exception | Error reconcileFailure) {
                failure.addSuppressed(reconcileFailure);
            }
            throw failure;
        }
        try {
            reconcileAudioIndex();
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

    /** Reconciles the library's audio index with the Store, timed as the {@code audio_index_reconcile} stage. */
    private void reconcileAudioIndex() throws Exception {
        run.metrics.measure("audio_index_reconcile", () -> {
            library.reconcileAudioIndex(store);
            return null;
        });
    }

    /**
     * Merges the Store rows with the run's committed journal (the journal wins, so Tracks downloaded
     * in this run are included), then publishes the downloaded but unpublished Tracks. The
     * playlist document is created, or an existing one adopted, only while the playlist has none; its
     * location is saved before the Tracks are marked published. A playlist that had one is not looked up
     * again, so a local playlist deleted since then neither fails the sync nor comes back.
     * The sync time is stamped only when all downloads completed with no failed Track of this playlist.
     */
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
        if (!pending.isEmpty() && playlist.documentUri().isBlank()) {
            StoredPlaylist source = playlist;
            String document = library.existingPlaylist(playlist);
            if (document.isBlank()) {
                document = run.metrics.measure("playlist_publish", () -> library.publish(source, tracks));
            }
            playlist = playlist.withDocument(document);
            store.putPlaylist(playlist);
            store.putTracks(pending.stream().map(StoredTrack::markPublished).toList());
            published = pending.size();
        }
        if (run.downloadsCompleted(playlist.url()) && run.completedWithoutFailure(playlist.url())) {
            synced = playlist.withLastSyncedAt(System.currentTimeMillis());
            store.putPlaylist(synced);
            playlist = synced;
        }
        return new Outcome(new ImportStages.Published(Optional.of(playlist), published), synced);
    }
}
