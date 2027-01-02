package com.audiopile.core.importing;

import com.audiopile.core.model.PlaylistEntry;
import com.audiopile.core.model.ProviderTrack;
import com.audiopile.core.model.StoredPlaylist;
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
     * Whether a remote playlist belongs to the local playlist with this name. Names are compared as the
     * filenames they produce, ignoring letter case, so a remote name with illegal characters still matches.
     */
    public static boolean belongsTo(StoredPlaylist playlist, String localName) {
        return filename(playlist.localPlaylist()).equalsIgnoreCase(filename(localName));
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

    /** Returns an entry for every downloaded Track, published before or not, for a playlist file that does not exist. */
    public static List<PlaylistEntry> allDownloaded(List<StoredTrack> tracks) {
        return tracks.stream()
                .filter(track -> StoredTrack.DOWNLOADED.equals(track.status()) && !track.localPath().isBlank())
                .map(stored -> new PlaylistEntry(stored.localPath(), stored.track().title(), stored.track().artist(),
                        stored.track().durationSeconds(), stored.key())).toList();
    }

    /**
     * Returns the entries of a local playlist plus the downloaded, not yet published Tracks at the end. A song the
     * playlist already has, as the same Audio or as another file of the same recording, is not added again.
     */
    public static List<PlaylistEntry> appendNew(List<PlaylistEntry> existing, List<StoredTrack> tracks) {
        java.util.Set<String> present = new java.util.HashSet<>();
        for (PlaylistEntry entry : existing) present.add(normalize(entry.getPath()));
        return appendMissing(existing, tracks.stream()
                .filter(track -> !track.published() && !present.contains(normalize(track.localPath()))
                        && !hasRecording(existing, track.track().title(), track.track().artist(),
                                track.track().durationSeconds())).toList());
    }

    /**
     * Returns the entries of one local playlist plus those of another that it does not have, in order, at the end.
     * It skips the same songs as {@link #appendNew}: the same Audio or another file of the same recording.
     */
    public static List<PlaylistEntry> combine(List<PlaylistEntry> target, List<PlaylistEntry> source) {
        List<PlaylistEntry> combined = new ArrayList<>(target);
        java.util.Set<String> present = new java.util.HashSet<>();
        for (PlaylistEntry entry : target) present.add(normalize(entry.getPath()));
        for (PlaylistEntry entry : source) {
            if (!hasRecording(target, entry.getTitle(), entry.getArtist(), entry.getDurationSeconds())
                    && present.add(normalize(entry.getPath()))) combined.add(entry);
        }
        return List.copyOf(combined);
    }

    /**
     * Whether the entries contain this recording: the same title, ignoring text in brackets, a known length within
     * two seconds and an artist in common. One shared artist is enough because files often name only the first one.
     */
    private static boolean hasRecording(List<PlaylistEntry> entries, String title, String artist, long seconds) {
        String plainTitle = plainText(title);
        if (plainTitle.isEmpty() || seconds <= 0) return false;
        return entries.stream().anyMatch(entry -> entry.getDurationSeconds() > 0
                && Math.abs(entry.getDurationSeconds() - seconds) <= 2
                && plainTitle.equals(plainText(entry.getTitle())) && shareArtist(entry.getArtist(), artist));
    }

    /** Whether two artist texts name at least one artist in common, or one of them names nobody. */
    private static boolean shareArtist(String first, String second) {
        java.util.Set<String> names = artists(first);
        java.util.Set<String> others = artists(second);
        return names.isEmpty() || others.isEmpty() || names.stream().anyMatch(others::contains);
    }

    /** Splits an artist text at commas, semicolons, slashes, ampersands and "feat" into plain names. */
    private static java.util.Set<String> artists(String text) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (String name : text.split("(?i)[,;/&]|\\b(?:feat|ft)\\b")) {
            String plain = plainText(name);
            if (!plain.isEmpty()) names.add(plain);
        }
        return names;
    }

    /** Lower-cases a text and keeps only its letters, marks and digits outside brackets. */
    private static String plainText(String text) {
        return text.replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", "").toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{M}\\p{N}]", "");
    }

    /** Lower-cases a path and converts backslashes to slashes so Windows and POSIX spellings compare equal. */
    private static String normalize(String value) {
        return value.replace('\\', '/').toLowerCase(Locale.ROOT);
    }
}
