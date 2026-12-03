package com.audiopile.app.recommendations;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.app.data.model.PlaylistEntry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Ranks online related recordings for a playlist and removes everything already in the library.
 * Signals: how many playlist seeds surface a song, its related-list position, playlist artist
 * overlap and personal artist affinity across the whole library.
 */
public final class OnlineRecommender {
    public static final int SEEDS_PER_ROUND = 6;
    private static final long MIN_SECONDS = 60;
    private static final long MAX_SECONDS = 15 * 60;
    private static final Pattern VIDEO_ID = Pattern.compile("\\[([A-Za-z0-9_-]{11})]");
    private static final Pattern NOT_A_SONG = Pattern.compile(
            "\\b(full album|playlist|mix|mixtape|compilation|non[- ]?stop|jukebox|hours?|reaction|podcast"
                    + "|interview|trailer|tutorial|karaoke)\\b");
    private static final Pattern DECORATION = Pattern.compile(
            "[(\\[][^)\\]]*\\b(official|video|audio|lyrics?|lyrical|visuali[sz]er|hd|4k|mv|m/v)\\b[^)\\]]*[)\\]]");
    private static final double[] WEIGHTS = {1.0, 0.5, 0.6, 0.4};

    private OnlineRecommender() {}

    /** Pick evenly spread playlist songs as search seeds, rotating with each refresh round.
     * Returns "artist title" queries; songs without titles are skipped.
     */
    public static List<String> seeds(List<PlaylistEntry> playlist, int round) {
        List<String> queries = new ArrayList<>();
        for (PlaylistEntry entry : playlist) {
            if (!entry.getTitle().isBlank()) queries.add((entry.getArtist() + " " + entry.getTitle()).strip());
        }
        if (queries.isEmpty()) return List.of();
        int count = Math.min(SEEDS_PER_ROUND, queries.size());
        int stride = Math.max(1, queries.size() / count);
        Set<String> result = new java.util.LinkedHashSet<>();
        for (int index = 0; index < count; index++) {
            result.add(queries.get((round * count + index * stride) % queries.size()));
        }
        return List.copyOf(result);
    }

    /** Merge per-seed related lists into one ranked list excluding library, playlist and added songs.
     * Each signal is max-normalized before weighting; duplicate uploads of a song merge into one.
     */
    public static List<OnlineSong> rank(Map<String, List<OnlineSong>> relatedBySeed, List<PlaylistEntry> playlist,
            List<LibraryTrack> library, Set<String> excludedUrls) {
        Owned owned = new Owned();
        Set<String> playlistArtists = new HashSet<>();
        for (PlaylistEntry entry : playlist) {
            owned.add(entry.getPath(), entry.getTitle(), entry.getArtist());
            playlistArtists.addAll(artists(entry.getArtist()));
        }
        Map<String, Integer> libraryArtists = new HashMap<>();
        for (LibraryTrack track : library) {
            owned.add(track.getRelativePlaylistPath(), track.getTitle(), track.getArtist());
            for (String artist : artists(track.getArtist())) libraryArtists.merge(artist, 1, Integer::sum);
        }
        Map<String, Scored> candidates = new LinkedHashMap<>();
        for (List<OnlineSong> related : relatedBySeed.values()) {
            Set<String> countedForSeed = new HashSet<>();
            for (int position = 0; position < related.size(); position++) {
                OnlineSong song = normalize(related.get(position));
                if (song == null || excludedUrls.contains(song.url()) || owned.contains(song)) continue;
                String key = titleKey(song.title()) + "\n" + String.join(",", new java.util.TreeSet<>(artists(song.artist())));
                Scored scored = candidates.computeIfAbsent(key, ignored -> new Scored(song));
                if (countedForSeed.add(key)) scored.signals[0] += 1;
                scored.signals[1] += 1.0 / (1 + position);
            }
        }
        double[] maxima = new double[WEIGHTS.length];
        for (Scored candidate : candidates.values()) {
            Set<String> names = artists(candidate.song.artist());
            candidate.signals[2] = names.stream().anyMatch(playlistArtists::contains) ? 1 : 0;
            candidate.signals[3] = Math.log1p(names.stream().mapToInt(n -> libraryArtists.getOrDefault(n, 0)).sum());
            for (int i = 0; i < maxima.length; i++) maxima[i] = Math.max(maxima[i], candidate.signals[i]);
        }
        for (Scored candidate : candidates.values()) {
            for (int i = 0; i < maxima.length; i++) {
                if (maxima[i] > 0) candidate.score += WEIGHTS[i] * candidate.signals[i] / maxima[i];
            }
        }
        return candidates.values().stream()
                .sorted(Comparator.comparingDouble((Scored item) -> item.score).reversed()
                        .thenComparing(item -> item.song.url()))
                .map(item -> item.song).toList();
    }

    /** Split "Artist - Title (Official Video)" uploads into clean title/artist fields.
     * Returns null for streams, very short/long uploads and obvious non-song videos.
     */
    static OnlineSong normalize(OnlineSong raw) {
        if (raw.url().isBlank() || raw.durationSeconds() < MIN_SECONDS || raw.durationSeconds() > MAX_SECONDS) {
            return null;
        }
        String name = raw.title();
        if (NOT_A_SONG.matcher(fold(name)).find()) return null;
        String artist = raw.artist().replaceAll("(?i)\\s*-\\s*topic$|vevo$|\\s+official$", "").strip();
        String title = name;
        int dash = name.indexOf(" - ");
        if (dash > 0) {
            artist = name.substring(0, dash).strip();
            title = name.substring(dash + 3);
        }
        title = DECORATION.matcher(title).replaceAll("").replaceAll("\\s{2,}", " ").strip();
        if (title.isBlank()) return null;
        return new OnlineSong(raw.url(), title, artist, raw.durationSeconds());
    }

    public static Set<String> artists(String value) {
        Set<String> result = new HashSet<>();
        for (String name : fold(value).split("\\s*(?:,|&|\\b(?:feat|ft)\\b\\.?|\\band\\b|\\bx\\b)\\s*")) {
            if (!name.isBlank()) result.add(name);
        }
        return result;
    }

    static String titleKey(String title) {
        String cleaned = DECORATION.matcher(fold(title)).replaceAll("");
        cleaned = cleaned.replaceAll("\\((?:feat|ft)\\.?[^)]*\\)", "");
        return cleaned.replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    private static String fold(String value) { return value.strip().toLowerCase(Locale.ROOT); }

    /** Library and playlist identities: downloaded file video IDs plus title/artist keys. */
    private static final class Owned {
        final Set<String> videoIds = new HashSet<>();
        final Map<String, Set<String>> titles = new HashMap<>();

        void add(String path, String title, String artist) {
            Matcher matcher = VIDEO_ID.matcher(path);
            while (matcher.find()) videoIds.add(matcher.group(1));
            String key = titleKey(title);
            if (!key.isEmpty()) titles.computeIfAbsent(key, ignored -> new HashSet<>()).addAll(artists(artist));
        }

        boolean contains(OnlineSong song) {
            String url = song.url();
            if (url.length() >= 11 && videoIds.contains(url.substring(url.length() - 11))) return true;
            Set<String> owners = titles.get(titleKey(song.title()));
            if (owners == null) return false;
            Set<String> names = artists(song.artist());
            return owners.isEmpty() || names.isEmpty() || names.stream().anyMatch(owners::contains);
        }
    }

    private static final class Scored {
        final OnlineSong song;
        final double[] signals = new double[WEIGHTS.length];
        double score;

        Scored(OnlineSong song) { this.song = song; }
    }
}
