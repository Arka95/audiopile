package com.audiopile.core.importing;

import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredTrack;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
/** Reconciles pending remote occurrences without replacing local M3U edits or ordering. */
public final class PlaylistPublication {
    private PlaylistPublication() {}

    public static String filename(String name) {
        String safe = name.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_")
                .replaceAll("^[. ]+|[. ]+$", "");
        if (safe.length() > 160) safe = safe.substring(0, 160);
        safe = safe.replaceAll("[. ]+$", "");
        if (safe.isBlank()) safe = "Playlist";
        if (safe.matches("(?i)^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\..*)?$")) safe = "_" + safe;
        return safe + ".m3u";
    }

    /** Retain per-occurrence M3U markers to make crash recovery idempotent.
     * Previously published rows never restore tracks deliberately removed in the editor.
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

    private static String normalize(String value) {
        return value.replace('\\', '/').toLowerCase(Locale.ROOT);
    }
}
