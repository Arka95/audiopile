package com.audiopile.app.recommendations;

import com.audiopile.app.data.model.LibraryTrack;
import com.audiopile.core.model.PlaylistEntry;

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

/** Ranks online related tracks for a playlist and removes everything already in the library.
 * Signals: how many playlist seeds surface a track, its related-list position, playlist artist
 * overlap and personal artist affinity across the whole library.
 */
public final class OnlineRecommender {
    public static final int SEEDS_PER_ROUND = 6;
    private static final long MIN_SECONDS = 60;
    private static final long MAX_SECONDS = 15 * 60;
    private static final Pattern VIDEO_ID = Pattern.compile("\\[([A-Za-z0-9_-]{11})]");
    private static final Pattern NOT_A_TRACK = Pattern.compile(
            "\\b(full album|playlist|mix|mixtape|compilation|non[- ]?stop|jukebox|hours?|reaction|podcast"
                    + "|interview|trailer|tutorial|karaoke|nobody expected .+ to be this funny"
                    + "|(?:race|match|game) highlights|press conference)\\b");
    private static final Pattern NARRATIVE_UPLOAD = Pattern.compile(
            "\\b(vlogs?|vlogging|pranks?|unboxing|daily routine|day in (?:my|our) life|shopping haul)\\b");
    private static final Pattern NARRATIVE_CHANNEL = Pattern.compile("\\b(vlogs?|vlogging|pranks?)\\b");
    private static final Pattern MUSIC_PRESENTATION = Pattern.compile(
            "\\b(lyrics?|lyrical|covers?|remix(?:es)?|acoustic|instrumental|concert|performance"
                    + "|live|visuali[sz]er|(?:official\\s+)?music\\s+video|official\\s+(?:audio|video))\\b");
    private static final Pattern DECORATION = Pattern.compile(
            "[(\\[][^)\\]]*\\b(official|video|audio|lyrics?|lyrical|visuali[sz]er|hd|4k|mv|m/v)\\b[^)\\]]*[)\\]]",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final double[] WEIGHTS = {1.0, 0.5, 0.6, 0.4};

    private OnlineRecommender() {}

    /** Pick evenly spread playlist tracks as search seeds, rotating with each refresh round.
     * Returns "artist title" queries; tracks without titles are skipped.
     */
    public static List<String> seeds(List<PlaylistEntry> playlist, int round) {
        Set<String> unique = new java.util.LinkedHashSet<>();
        for (PlaylistEntry entry : playlist) {
            if (!entry.getTitle().isBlank()) unique.add((entry.getArtist() + " " + entry.getTitle()).strip());
        }
        List<String> queries = List.copyOf(unique);
        if (queries.isEmpty()) return List.of();
        int count = Math.min(SEEDS_PER_ROUND, queries.size());
        Set<String> result = new java.util.LinkedHashSet<>();
        for (int index = 0; index < count; index++) {
            result.add(queries.get(Math.floorMod(index * queries.size() / count + round, queries.size())));
        }
        return List.copyOf(result);
    }

    /** Merge per-seed related lists into one ranked list excluding library, playlist and added tracks.
     * Each signal is max-normalized before weighting; duplicate uploads of a track merge into one.
     */
    public static List<OnlineTrack> rank(Map<String, List<OnlineTrack>> relatedBySeed, List<PlaylistEntry> playlist,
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
        Set<String> excludedTracks = new HashSet<>();
        for (List<OnlineTrack> related : relatedBySeed.values()) {
            for (OnlineTrack raw : related) {
                OnlineTrack track = normalize(raw);
                if (track != null && excludedUrls.contains(track.url())) excludedTracks.add(trackKey(track));
            }
        }
        Map<String, Scored> byUrl = new HashMap<>();
        for (String seed : new java.util.TreeSet<>(relatedBySeed.keySet())) {
            List<OnlineTrack> related = relatedBySeed.get(seed);
            Set<String> countedForSeed = new HashSet<>();
            for (int position = 0; position < related.size(); position++) {
                OnlineTrack track = normalize(related.get(position));
                if (track == null || excludedUrls.contains(track.url()) || owned.contains(track)
                        || excludedTracks.contains(trackKey(track))) continue;
                String key = trackKey(track);
                Scored scored = byUrl.get(track.url());
                if (scored == null) scored = candidates.computeIfAbsent(key, ignored -> new Scored(track));
                byUrl.put(track.url(), scored);
                if (countedForSeed.add(scored.track.url())) {
                    scored.signals[0] += 1;
                    scored.signals[1] += 1.0 / (1 + position);
                }
            }
        }
        double[] maxima = new double[WEIGHTS.length];
        for (Scored candidate : candidates.values()) {
            Set<String> names = artists(candidate.track.artist());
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
                        .thenComparing(item -> item.track.url()))
                .map(item -> item.track).toList();
    }

    /** Split "Artist - Title (Official Video)" uploads into clean title/artist fields.
     * Returns null for streams, very short/long uploads and obvious non-track videos.
     */
    static OnlineTrack normalize(OnlineTrack raw) {
        if (raw.url().isBlank() || raw.durationSeconds() < MIN_SECONDS || raw.durationSeconds() > MAX_SECONDS) {
            return null;
        }
        String name = raw.title();
        if (NOT_A_TRACK.matcher(fold(name)).find()) return null;
        boolean musicPresentation = raw.musicPresentation() || MUSIC_PRESENTATION.matcher(fold(name)).find();
        if ((NARRATIVE_UPLOAD.matcher(fold(name)).find()
                || NARRATIVE_CHANNEL.matcher(fold(raw.artist())).find())
                && !musicPresentation) return null;
        String artist = channelArtist(raw.artist());
        String title = name;
        int dash = name.indexOf(" - ");
        if (dash > 0) {
            artist = name.substring(0, dash).strip();
            title = name.substring(dash + 3);
        }
        title = cleanTitle(title);
        if (title.isBlank()) return null;
        return new OnlineTrack(raw.url(), title, artist, raw.durationSeconds(),
                musicPresentation && (NARRATIVE_CHANNEL.matcher(fold(artist)).find()
                        || NARRATIVE_UPLOAD.matcher(fold(title)).find()));
    }

    /** Presents an upload as a song: removes "(Official Video)"-style decoration, the channel's "- Topic"/"VEVO"
     * ending and a leading "Artist - " that repeats the channel name. Unlike normalize it rejects nothing.
     */
    public static OnlineTrack asSong(OnlineTrack raw) {
        String artist = channelArtist(raw.artist());
        String title = cleanTitle(raw.title());
        String prefix = artist + " - ";
        if (!artist.isEmpty() && title.regionMatches(true, 0, prefix, 0, prefix.length())) {
            title = title.substring(prefix.length()).strip();
        }
        return new OnlineTrack(raw.url(), title.isBlank() ? raw.title() : title, artist, raw.durationSeconds(),
                raw.musicPresentation());
    }

    private static String channelArtist(String channel) {
        return channel.replaceAll("(?i)\\s*-\\s*topic$|vevo$|\\s+official$", "").strip();
    }

    public static Set<String> artists(String value) {
        Set<String> result = new HashSet<>();
        for (String name : fold(value).split("\\s*(?:,|&|\\b(?:feat|ft)\\b\\.?|\\band\\b|\\bx\\b)\\s*")) {
            if (!name.isBlank()) result.add(name);
        }
        return result;
    }

    static String titleKey(String title) {
        String cleaned = cleanTitle(fold(title));
        cleaned = cleaned.replaceAll("\\((?:feat|ft)\\.?[^)]*\\)", "");
        return cleaned.replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    private static String fold(String value) { return value.strip().toLowerCase(Locale.ROOT); }

    /** Identify alternate uploads by their cleaned track metadata, independent of channel decoration. */
    public static String trackKey(OnlineTrack track) {
        return titleKey(track.title()) + "\n" + String.join(",", new java.util.TreeSet<>(artists(track.artist())));
    }

    /** Match a suggested track to permanent library audio by the same identity rules as exclusion. */
    public static LibraryTrack findOwned(OnlineTrack track, List<LibraryTrack> library) {
        Owned owned = new Owned();
        for (LibraryTrack libraryTrack : library) {
            owned.add(libraryTrack.getRelativePlaylistPath(), libraryTrack.getTitle(), libraryTrack.getArtist());
            if (owned.contains(track)) return libraryTrack;
        }

        return null;
    }

    /** Prune a restored ranking against local ownership without provider requests or changing its order. */
    public static List<OnlineTrack> unowned(List<OnlineTrack> tracks, List<PlaylistEntry> playlist,
            List<LibraryTrack> library, Set<String> excluded) {
        Owned owned = new Owned();
        for (PlaylistEntry entry : playlist) owned.add(entry.getPath(), entry.getTitle(), entry.getArtist());
        for (LibraryTrack track : library) owned.add(track.getRelativePlaylistPath(), track.getTitle(), track.getArtist());
        return tracks.stream().filter(track -> normalize(track) != null)
                .filter(track -> !excluded.contains(track.url()) && !owned.contains(track)).toList();
    }

    private static String cleanTitle(String title) {
        return DECORATION.matcher(title).replaceAll("")
                .replaceAll("(?i)\\s*[-|:]?\\s*\\bofficial\\s+(?:music\\s+)?(?:video|audio|lyric video)\\s*$", "")
                .replaceAll("\\s{2,}", " ").strip();
    }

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

        boolean contains(OnlineTrack track) {
            String url = track.url();
            if (url.length() >= 11 && videoIds.contains(url.substring(url.length() - 11))) return true;
            Set<String> owners = titles.get(titleKey(track.title()));
            if (owners == null) return false;
            Set<String> names = artists(track.artist());
            return owners.isEmpty() || names.isEmpty() || names.stream().anyMatch(owners::contains);
        }
    }

    private static final class Scored {
        final OnlineTrack track;
        final double[] signals = new double[WEIGHTS.length];
        double score;

        Scored(OnlineTrack track) { this.track = track; }
    }
}
