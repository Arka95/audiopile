package com.audiopile.app.importing;

import com.audiopile.app.data.catalog.CatalogPlaylist;
import com.audiopile.app.data.catalog.CatalogSong;
import com.audiopile.app.data.catalog.CatalogStore;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Imports provider metadata and checkpoints additions before any song downloads begin. */
final class ImportPlaylistAction implements ImportAction<ImportContracts.Request, ImportContracts.Prepared> {
    private final CatalogStore store;
    private final PlaylistImport importer;
    private final ImportWorkflow.Library library;
    private final ImportRun run;

    ImportPlaylistAction(CatalogStore store, PlaylistImport importer, ImportWorkflow.Library library, ImportRun run) {
        this.store = store;
        this.importer = importer;
        this.library = library;
        this.run = run;
    }

    @Override public ImportContracts.Prepared execute(ImportContracts.Request request) throws Exception {
        run.cancellation.check();
        String url = request.playlist().url();
        CatalogPlaylist playlist = store.playlist(url);
        if (request.retryOnly()) {
            if (playlist == null) {
                throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1, "The queued playlist has no catalog.");
            }
        } else {
            run.progress("reading_playlist", playlist == null ? "" : playlist.name(), 0, "", 0);
            RemotePlaylist remote = run.metrics.measure("playlist_extract",
                    () -> importer.importPlaylist(request.playlist(), run.cancellation));
            validate(remote, url);
            playlist = new CatalogPlaylist(url, remote.name(), playlist == null ? "" : playlist.documentUri(),
                    remote.countVerified(), remote.expectedCount(), System.currentTimeMillis(),
                    CatalogPlaylist.inferType(url), playlist == null ? 0 : playlist.lastSyncedAt());
            store.putPlaylist(playlist);
            run.metrics.measure("catalog_update", () -> {
                append(remote, store.songs(url));
                return null;
            });
        }
        for (CatalogSong song : store.songs(url)) {
            if (library.blacklisted(song.track())) store.deleteSong(song.key());
        }
        ImportContracts.Prepared prepared = new ImportContracts.Prepared(playlist, store.songs(url));
        run.prepared(prepared);
        return prepared;
    }

    private void validate(RemotePlaylist remote, String url) throws Exception {
        if (!remote.url().equals(url)) {
            throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1,
                    "Imported metadata belongs to a different playlist.");
        }
        for (CatalogPlaylist other : store.playlists()) {
            if (!other.url().equals(url) && PlaylistPublication.filename(other.name())
                    .equalsIgnoreCase(PlaylistPublication.filename(remote.name()))) {
                throw new ImportFailure(ImportFailure.Code.INVALID_INPUT, -1,
                        "Playlist names produce the same portable filename.");
            }
        }
    }

    private void append(RemotePlaylist remote, List<CatalogSong> previous) throws Exception {
        Map<String, List<CatalogSong>> occurrences = new HashMap<>();
        for (CatalogSong song : previous) {
            occurrences.computeIfAbsent(song.track().identity(), ignored -> new ArrayList<>()).add(song);
        }
        Map<String, Integer> seen = new HashMap<>();
        int nextPosition = previous.stream().mapToInt(song -> song.track().position()).max().orElse(0);
        for (RemoteTrack track : remote.tracks()) {
            if (library.blacklisted(track)) continue;
            int occurrence = seen.merge(track.identity(), 1, Integer::sum);
            List<CatalogSong> existing = occurrences.getOrDefault(track.identity(), List.of());
            if (occurrence <= existing.size()) {
                CatalogSong original = existing.get(occurrence - 1);
                CatalogSong updated = original.withArtwork(track);
                if (!updated.equals(original)) store.putSong(updated);
            } else {
                RemoteTrack appended = new RemoteTrack(track.songId(), track.title(), track.artist(),
                        track.album(), ++nextPosition, track.durationSeconds(), track.songUrl(),
                        track.artworkUrl(), track.playlistArtworkUrl());
                String key = ImportIds.hash(remote.url() + "\n" + track.identity()) + ":" + occurrence;
                store.putSong(CatalogSong.pending(key, remote.url(), appended));
            }
        }
    }
}
