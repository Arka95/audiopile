package com.audiopile.core.store;

import com.audiopile.core.interfaces.IPlaylistStore;
import com.audiopile.core.model.StableIds;
import com.audiopile.core.model.StoredPlaylist;
import com.audiopile.core.model.StoredTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
/**
 * Unions two stores (typically the drive's CSV store into the device SQLite store) without duplicating track
 * occurrences or losing download checkpoints.
 *
 * <p>Rules: playlists merge by URL, tracks by identity plus occurrence index within the playlist, explicit
 * blacklist entries win over both snapshots, and a row missing from the source never deletes anything from the
 * target. Static and stateless; the caller provides any locking.
 */
public final class StoreMerge {
    private StoreMerge() {}

    /**
     * Merges {@code source} into {@code target} in place, one playlist at a time: playlist metadata first, then
     * its tracks, and finally a sweep that deletes every blacklisted track still in the target (including ones
     * that were already there before the merge). Not atomic by itself; callers run it inside a target
     * transaction when they need all-or-nothing.
     */
    public static void merge(IPlaylistStore target, IPlaylistStore source, TrackBlacklist blacklist) throws IOException {
        Set<String> keys = new HashSet<>();
        for (StoredPlaylist playlist : target.playlists()) {
            for (StoredTrack track : target.tracks(playlist.url())) keys.add(track.key());
        }
        for (StoredPlaylist incoming : source.playlists()) {
            StoredPlaylist current = target.playlist(incoming.url());
            if (current == null) {
                target.putPlaylist(incoming);
            } else {
                // The side with the newer updatedAt supplies name, counts, type and timestamp; the existing
                // document location is kept (it is device-specific) and the latest sync time is never lowered.
                StoredPlaylist newer = incoming.updatedAt() > current.updatedAt() ? incoming : current;
                target.putPlaylist(new StoredPlaylist(current.url(),
                        newer.name().isBlank() ? current.name() : newer.name(),
                        current.documentUri().isBlank() ? incoming.documentUri() : current.documentUri(),
                        newer.countVerified(), newer.expectedCount(), newer.updatedAt(), newer.type(),
                        Math.max(current.lastSyncedAt(), incoming.lastSyncedAt())));
            }
            mergeTracks(target, source.tracks(incoming.url()), incoming.url(), blacklist, keys);
        }
        for (StoredPlaylist playlist : target.playlists()) {
            for (StoredTrack track : target.tracks(playlist.url())) {
                if (blacklist.contains(track.track())) target.deleteTrack(track.key());
            }
        }
    }

    /**
     * Merges one playlist's incoming tracks into the target. Incoming tracks are matched to existing ones by
     * identity and by how many times that identity has appeared so far (so a track listed twice stays two rows).
     * Extra occurrences are inserted, getting a fresh unique key if theirs is already taken anywhere in the
     * target. For matches the existing key and source profile stay, a downloaded incoming checkpoint replaces a
     * not-yet-downloaded one, {@code published} is OR-ed, and cover art is taken from the incoming track; a row
     * is written only when the result differs.
     *
     * @param keys every track key in the target, updated as keys are claimed
     */
    private static void mergeTracks(IPlaylistStore target, List<StoredTrack> incoming, String url,
                                   TrackBlacklist blacklist, Set<String> keys) throws IOException {
        Map<String, List<StoredTrack>> identities = new HashMap<>();
        for (StoredTrack track : target.tracks(url)) {
            identities.computeIfAbsent(track.track().identity(), ignored -> new ArrayList<>()).add(track);
        }
        Map<String, Integer> seen = new HashMap<>();
        for (StoredTrack track : incoming) {
            if (blacklist.contains(track.track())) continue;
            int occurrence = seen.merge(track.track().identity(), 1, Integer::sum);
            List<StoredTrack> existing = identities.getOrDefault(track.track().identity(), List.of());
            if (occurrence > existing.size()) {
                if (!keys.add(track.key())) {
                    String key = StableIds.hash(url + "\n" + track.track().identity()) + ":" + occurrence;
                    while (!keys.add(key)) key += ":merged";
                    track = new StoredTrack(key, url, track.track(), track.youtubeUrl(), track.localPath(),
                            track.status(), track.errorCode(), track.returnCode(), track.attemptRunId(),
                            track.attempts(), track.published(), track.sourceProfile());
                }
                target.putTrack(track);
                continue;
            }
            StoredTrack current = existing.get(occurrence - 1);
            StoredTrack checkpoint = !StoredTrack.DOWNLOADED.equals(current.status())
                    && StoredTrack.DOWNLOADED.equals(track.status()) && !track.localPath().isBlank() ? track : current;
            StoredTrack merged = new StoredTrack(current.key(), url, current.withCoverArt(track.track()).track(),
                    checkpoint.youtubeUrl().isBlank() ? track.youtubeUrl() : checkpoint.youtubeUrl(),
                    checkpoint.localPath(), checkpoint.status(), checkpoint.errorCode(), checkpoint.returnCode(),
                    checkpoint.attemptRunId(), checkpoint.attempts(), current.published() || track.published(),
                    current.sourceProfile());
            if (!merged.equals(current)) target.putTrack(merged);
        }
    }
}
