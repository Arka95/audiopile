package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.IImportLibrary;
import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.StableIds;

import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
/**
 * Workflow step 1: reads an {@code ImportStages.Request} and hands a {@code Prepared} stage (the
 * playlist and its stored Track occurrences) to the download step. For a normal import it reads the
 * provider playlist, validates it, saves the playlist and appends newly found Tracks to the Store;
 * for a retry-only request it skips the provider and reuses what is stored. Blacklisted Tracks are
 * removed in both cases, and all Store changes are made before any audio download starts.
 */
final class ImportPlaylistAction implements IImportAction<ImportStages.Request, ImportStages.Prepared> {
    private final IPlaylistStore store;
    private final IPlaylistImporter importer;
    private final IImportLibrary library;
    private final ImportRun run;

    ImportPlaylistAction(IPlaylistStore store, IPlaylistImporter importer, IImportLibrary library, ImportRun run) {
        this.store = store;
        this.importer = importer;
        this.library = library;
        this.run = run;
    }

    /**
     * Loads the playlist (from the provider, or only from the Store when retrying), persists it with
     * the new Tracks, deletes Tracks the library blacklists, and returns the resulting Store rows.
     * A retry-only request for a playlist the Store does not know is rejected as invalid input.
     */
    @Override public ImportStages.Prepared execute(ImportStages.Request request) throws Exception {
        run.cancellation.check();
        String url = request.playlist().url();
        StoredPlaylist playlist = store.playlist(url);
        if (request.retryOnly()) {
            if (playlist == null) {
                throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "The queued playlist has no store.");
            }
        } else {
            run.progress("reading_playlist", playlist == null ? "" : playlist.name(), 0, "", 0);
            ProviderPlaylist remote = run.metrics.measure("playlist_extract",
                    () -> importer.importPlaylist(request.playlist(), run.cancellation));
            playlist = save(remote, url, playlist);
        }
        return prepare(playlist);
    }

    /**
     * Same Store work as {@link #execute(ImportStages.Request)} for a playlist that was already read from the
     * provider (for example one staged by the multi-playlist job): validates it, saves the playlist, appends
     * newly found Tracks and removes blacklisted ones, then returns the resulting Store rows.
     */
    ImportStages.Prepared execute(ProviderPlaylist remote) throws Exception {
        run.cancellation.check();
        String url = remote.url();
        return prepare(save(remote, url, store.playlist(url)));
    }

    /**
     * Validates that the provider playlist is the requested {@code url} (and does not clash with another
     * stored playlist), upserts the playlist row keeping its document and last sync time, and appends the
     * Tracks the Store does not know yet. {@code existing} is the stored playlist for the URL, or {@code null}.
     */
    private StoredPlaylist save(ProviderPlaylist remote, String url, StoredPlaylist existing) throws Exception {
        validate(remote, url);
        StoredPlaylist playlist = new StoredPlaylist(url, remote.name(),
                existing == null ? "" : existing.documentUri(),
                remote.countVerified(), remote.expectedCount(), System.currentTimeMillis(),
                StoredPlaylist.inferType(url), existing == null ? 0 : existing.lastSyncedAt());
        store.putPlaylist(playlist);
        run.metrics.measure("store_update", () -> {
            append(remote, store.tracks(url));
            return null;
        });
        return playlist;
    }

    /** Removes blacklisted Tracks from the Store and returns the playlist with its remaining Track rows, which the run remembers for recovery publication. */
    private ImportStages.Prepared prepare(StoredPlaylist playlist) throws Exception {
        String url = playlist.url();
        for (StoredTrack track : store.tracks(url)) {
            if (library.blacklisted(track.track())) store.deleteTrack(track.key());
        }
        ImportStages.Prepared prepared = new ImportStages.Prepared(playlist, store.tracks(url));
        run.prepared(prepared);
        return prepared;
    }

    /**
     * Rejects provider metadata that belongs to a different playlist URL, or whose name would map to
     * the same portable playlist filename as another stored playlist (which would overwrite its file).
     */
    private void validate(ProviderPlaylist remote, String url) throws Exception {
        if (!remote.url().equals(url)) {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1,
                    "Imported metadata belongs to a different playlist.");
        }
        for (StoredPlaylist other : store.playlists()) {
            if (!other.url().equals(url) && PlaylistPublication.filename(other.name())
                    .equalsIgnoreCase(PlaylistPublication.filename(remote.name()))) {
                throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1,
                        "Playlist names produce the same portable filename.");
            }
        }
    }

    /**
     * Merges the provider's Track list into the Store by identity and occurrence number, so a Track
     * listed twice stays two rows. Existing rows only get refreshed CoverArt references; unseen
     * occurrences are appended as pending rows after the highest stored position with a stable key
     * derived from the playlist URL, identity and occurrence. Nothing is ever removed here. All changed rows
     * are saved with one Store write.
     */
    private void append(ProviderPlaylist remote, List<StoredTrack> previous) throws Exception {
        Map<String, List<StoredTrack>> occurrences = new HashMap<>();
        for (StoredTrack track : previous) {
            occurrences.computeIfAbsent(track.track().identity(), ignored -> new ArrayList<>()).add(track);
        }
        Map<String, Integer> seen = new HashMap<>();
        List<StoredTrack> changes = new ArrayList<>();
        int nextPosition = previous.stream().mapToInt(track -> track.track().position()).max().orElse(0);
        for (ProviderTrack track : remote.tracks()) {
            if (library.blacklisted(track)) continue;
            int occurrence = seen.merge(track.identity(), 1, Integer::sum);
            List<StoredTrack> existing = occurrences.getOrDefault(track.identity(), List.of());
            if (occurrence <= existing.size()) {
                StoredTrack original = existing.get(occurrence - 1);
                StoredTrack updated = original.withCoverArt(track);
                if (!updated.equals(original)) changes.add(updated);
            } else {
                ProviderTrack appended = new ProviderTrack(track.trackId(), track.title(), track.artist(),
                        track.album(), ++nextPosition, track.durationSeconds(), track.trackUrl(),
                        track.coverArtUrl(), track.playlistCoverArtUrl());
                String key = StableIds.hash(remote.url() + "\n" + track.identity()) + ":" + occurrence;
                changes.add(StoredTrack.pending(key, remote.url(), appended));
            }
        }
        store.putTracks(changes);
    }
}
