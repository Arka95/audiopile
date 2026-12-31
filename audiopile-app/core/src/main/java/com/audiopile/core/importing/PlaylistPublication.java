package com.audiopile.core.importing;

import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredTrack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
/**
 * Pure helpers for the portable M3U playlist: building a safe filename from a playlist name and
 * merging newly downloaded Tracks into an existing entry list. The merge only adds what is missing
 * and never reorders or removes entries, so edits the user made to the playlist file survive.
 */
public final class PlaylistPublication {
    private PlaylistPublication() {}

    /**
     * Turns a playlist name into a portable {@code .m3u} filename: replaces characters illegal on
     * common filesystems, strips leading/trailing dots and spaces, caps the length at 160, falls back
     * to "Playlist" when empty, and prefixes reserved device names such as CON or LPT1 with an underscore.
     */
    public static String filename(String name) {
        String safe = name.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_")
                .replaceAll("^[. ]+|[. ]+$", "");
        if (safe.length() > 160) safe = safe.substring(0, 160);
        safe = safe.replaceAll("[. ]+$", "");
        if (safe.isBlank()) safe = "Playlist";
        if (safe.matches("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?$")) safe = "_" + safe;
        return safe + ".m3u";
    }

    /**
     * Returns the entries plus every downloaded, not yet published Track that is missing. Entries
     * carry an import key (the Track's Store key) so a repeated run, for example after a crash, does
     * not add them twice. A pending Track whose Audio path already appears as an unmarked entry
     * adopts that entry (it just gets the key) instead of a duplicate. Published Tracks never come
     * back, so entries the user removed stay removed.
     */
    public static List<PlaylistEntry> appendMissing(List<PlaylistEntry> existing, List<StoredTrack> tracks) {
        List<PlaylistEntry> result = new ArrayList<>(existing);
        java.util.Set<String> known = new java.util.HashSet<>();
        Map<String, java.util.ArrayDeque<Integer>> unmarked = new HashMap<>();
        for (int index = 0; index < result.size(); index++) {
            PlaylistEntry entry = result.get(index);
            if (entry.getImportKey().isBlank()) {
                unmarked.computeIfAbsent(normalize(entry.getPath()), ignored -> new java.util.ArrayDeque<>()).add(index);
            } else {
                known.add(entry.getImportKey());
            }
        }
        for (StoredTrack stored : tracks) {
            // A published Track whose key marker was lost still owns its unmarked entry; reserve it so a pending Track at the same path cannot take it.
            if (stored.published() && !known.contains(stored.key())) {
                java.util.ArrayDeque<Integer> matches = unmarked.get(normalize(stored.localPath()));
                if (matches != null && !matches.isEmpty()) matches.removeFirst();
            }
        }
        for (StoredTrack stored : tracks) {
            if (!StoredTrack.DOWNLOADED.equals(stored.status()) || stored.localPath().isBlank()
                    || stored.published() || known.contains(stored.key())) continue;
            String path = normalize(stored.localPath());
            java.util.ArrayDeque<Integer> matches = unmarked.get(path);
            if (matches != null && !matches.isEmpty()) {
                int index = matches.removeFirst();
                PlaylistEntry entry = result.get(index);
                result.set(index, entry.withImportKey(stored.key()));
            } else {
                ProviderTrack track = stored.track();
                result.add(new PlaylistEntry(stored.localPath(), track.title(), track.artist(),
                        track.durationSeconds(), stored.key()));
            }
            known.add(stored.key());
        }
        return result;
    }

    /** Lower-cases a path and converts backslashes to slashes so Windows and POSIX spellings compare equal. */
    private static String normalize(String value) {
        return value.replace('\\', '/').toLowerCase(Locale.ROOT);
    }
}
