package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.ImportIds;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Unions portable catalog additions with phone checkpoints without duplicating song occurrences. */
public final class CatalogMerge {
    private CatalogMerge() {}

    /** Merge sources by URL and songs by identity plus occurrence, retaining downloaded checkpoints.
     * Explicit song exclusions win over both snapshots; missing CSV rows never imply deletion.
     */
    public static void merge(CatalogStore target, CatalogStore source, SongBlacklist blacklist) throws IOException {
        Set<String> keys = new HashSet<>();
        for (CatalogPlaylist playlist : target.playlists()) {
            for (CatalogSong song : target.songs(playlist.url())) keys.add(song.key());
        }
        for (CatalogPlaylist incoming : source.playlists()) {
            CatalogPlaylist current = target.playlist(incoming.url());
            if (current == null) {
                target.putPlaylist(incoming);
            } else {
                CatalogPlaylist newer = incoming.updatedAt() > current.updatedAt() ? incoming : current;
                target.putPlaylist(new CatalogPlaylist(current.url(),
                        newer.name().isBlank() ? current.name() : newer.name(),
                        current.documentUri().isBlank() ? incoming.documentUri() : current.documentUri(),
                        newer.countVerified(), newer.expectedCount(), newer.updatedAt(), newer.type(),
                        Math.max(current.lastSyncedAt(), incoming.lastSyncedAt())));
            }
            mergeSongs(target, source.songs(incoming.url()), incoming.url(), blacklist, keys);
        }
        for (CatalogPlaylist playlist : target.playlists()) {
            for (CatalogSong song : target.songs(playlist.url())) {
                if (blacklist.contains(song.track())) target.deleteSong(song.key());
            }
        }
    }

    private static void mergeSongs(CatalogStore target, List<CatalogSong> incoming, String url,
                                   SongBlacklist blacklist, Set<String> keys) throws IOException {
        Map<String, List<CatalogSong>> identities = new HashMap<>();
        for (CatalogSong song : target.songs(url)) {
            identities.computeIfAbsent(song.track().identity(), ignored -> new ArrayList<>()).add(song);
        }
        Map<String, Integer> seen = new HashMap<>();
        for (CatalogSong song : incoming) {
            if (blacklist.contains(song.track())) continue;
            int occurrence = seen.merge(song.track().identity(), 1, Integer::sum);
            List<CatalogSong> existing = identities.getOrDefault(song.track().identity(), List.of());
            if (occurrence > existing.size()) {
                if (!keys.add(song.key())) {
                    String key = ImportIds.hash(url + "\n" + song.track().identity()) + ":" + occurrence;
                    while (!keys.add(key)) key += ":merged";
                    song = new CatalogSong(key, url, song.track(), song.youtubeUrl(), song.localPath(),
                            song.status(), song.errorCode(), song.returnCode(), song.attemptRunId(),
                            song.attempts(), song.published(), song.sourceProfile());
                }
                target.putSong(song);
                continue;
            }
            CatalogSong current = existing.get(occurrence - 1);
            CatalogSong checkpoint = !CatalogSong.DOWNLOADED.equals(current.status())
                    && CatalogSong.DOWNLOADED.equals(song.status()) && !song.localPath().isBlank() ? song : current;
            CatalogSong merged = new CatalogSong(current.key(), url, current.withArtwork(song.track()).track(),
                    checkpoint.youtubeUrl().isBlank() ? song.youtubeUrl() : checkpoint.youtubeUrl(),
                    checkpoint.localPath(), checkpoint.status(), checkpoint.errorCode(), checkpoint.returnCode(),
                    checkpoint.attemptRunId(), checkpoint.attempts(), current.published() || song.published(),
                    current.sourceProfile());
            if (!merged.equals(current)) target.putSong(merged);
        }
    }
}
