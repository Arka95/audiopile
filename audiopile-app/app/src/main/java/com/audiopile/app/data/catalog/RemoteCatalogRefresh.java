package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.ImportIds;
import com.audiopile.app.importing.Playlist;
import com.audiopile.app.importing.PlaylistImport;
import com.audiopile.app.importing.RemotePlaylist;
import com.audiopile.app.importing.RemoteTrack;
import com.audiopile.app.importing.SongRetryHandler;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reconciles provider membership and portable catalogs without a downloader or local-file effects. */
public final class RemoteCatalogRefresh {
    public record Report(int refreshed, int incomplete, int failed) {}

    public interface Export {
        void save(CatalogStore store) throws IOException;
    }

    private final CatalogStore store;
    private final PlaylistImport importer;
    private final SongBlacklist blacklist;
    private final SongRetryHandler.Cancellation cancellation;
    private final Export export;

    public RemoteCatalogRefresh(CatalogStore store, PlaylistImport importer, SongBlacklist blacklist,
                                SongRetryHandler.Cancellation cancellation, Export export) {
        this.store = store;
        this.importer = importer;
        this.blacklist = blacklist;
        this.cancellation = cancellation;
        this.export = export;
    }

    /** Visit the reconciled catalog once, isolating provider failures from successful snapshots.
     * Invalid or unavailable provider responses leave that playlist untouched; storage failures stop the run.
     */
    public Report run() throws Exception {
        int refreshed = 0;
        int incomplete = 0;
        int failed = 0;
        for (CatalogPlaylist playlist : store.playlists()) {
            cancellation.check();
            RemotePlaylist remote;
            try {
                Playlist source = importer.canonical(new Playlist(playlist.url()));
                remote = importer.importPlaylist(source, cancellation);
                if (remote == null || !source.equals(remote.source())) {
                    throw new IllegalArgumentException("The provider returned a different playlist.");
                }
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (Exception unavailable) {
                cancellation.check();
                failed++;
                continue;
            }
            cancellation.check();
            replace(playlist, remote);
            refreshed++;
            if (!remote.countVerified()) incomplete++;
        }
        return new Report(refreshed, incomplete, failed);
    }

    /** Commit provider order and metadata, pruning absent occurrences only for complete snapshots.
     * Export failures restore the prior database/CSV membership so a later union cannot revive stale rows.
     */
    private void replace(CatalogPlaylist original, RemotePlaylist remote) throws IOException {
        List<CatalogSong> previous = store.songs(original.url());
        List<CatalogSong> updated = reconcile(original.url(), previous, remote);
        CatalogPlaylist playlist = new CatalogPlaylist(original.url(), remote.name(), original.documentUri(),
                remote.countVerified(), remote.expectedCount(), System.currentTimeMillis(),
                original.type(), original.lastSyncedAt());
        store.replacePlaylist(playlist, updated);
        try {
            export.save(store);
        } catch (IOException | RuntimeException failure) {
            try {
                store.replacePlaylist(original, previous);
                export.save(store);
            } catch (IOException | RuntimeException recovery) {
                failure.addSuppressed(recovery);
            }
            throw failure;
        }
    }

    private List<CatalogSong> reconcile(String url, List<CatalogSong> previous, RemotePlaylist remote) {
        Map<String, ArrayDeque<CatalogSong>> occurrences = new HashMap<>();
        for (CatalogSong song : previous) {
            occurrences.computeIfAbsent(song.track().identity(), ignored -> new ArrayDeque<>()).add(song);
        }
        Map<String, Integer> counts = new HashMap<>();
        List<CatalogSong> result = new ArrayList<>();
        Set<String> retained = new HashSet<>();
        Set<String> keys = new HashSet<>();
        for (CatalogSong song : previous) keys.add(song.key());
        int position = 0;
        for (RemoteTrack track : remote.tracks()) {
            int occurrence = counts.merge(track.identity(), 1, Integer::sum);
            if (blacklist.contains(track)) continue;
            ArrayDeque<CatalogSong> matches = occurrences.get(track.identity());
            CatalogSong existing = matches == null ? null : matches.pollFirst();
            RemoteTrack ordered = position(track, ++position);
            CatalogSong song = existing == null
                    ? CatalogSong.pending(newKey(url, track, occurrence, keys), url, ordered)
                    : metadata(existing, ordered);
            result.add(song);
            retained.add(song.key());
        }
        if (!remote.countVerified()) {
            for (CatalogSong song : previous) {
                if (!retained.contains(song.key()) && !blacklist.contains(song.track())) {
                    result.add(metadata(song, position(song.track(), ++position)));
                }
            }
        }
        return List.copyOf(result);
    }

    private static String newKey(String url, RemoteTrack track, int occurrence, Set<String> keys) {
        String base = ImportIds.hash(url + "\n" + track.identity()) + ":" + occurrence;
        String key = base;
        int suffix = 0;
        while (!keys.add(key)) key = base + ":" + ++suffix;
        return key;
    }

    private static RemoteTrack position(RemoteTrack track, int position) {
        return new RemoteTrack(track.songId(), track.title(), track.artist(), track.album(),
                position, track.durationSeconds(), track.songUrl(), track.artworkUrl(), track.playlistArtworkUrl());
    }

    private static CatalogSong metadata(CatalogSong song, RemoteTrack track) {
        RemoteTrack artwork = track.withArtwork(
                track.artworkUrl().isBlank() ? song.track().artworkUrl() : track.artworkUrl(),
                track.playlistArtworkUrl().isBlank() ? song.track().playlistArtworkUrl() : track.playlistArtworkUrl());
        return new CatalogSong(song.key(), song.playlistUrl(), artwork, song.youtubeUrl(), song.localPath(),
                song.status(), song.errorCode(), song.returnCode(), song.attemptRunId(), song.attempts(),
                song.published(), song.sourceProfile());
    }
}
