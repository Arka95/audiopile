package com.audiopile.core.importing;

import com.audiopile.core.model.AudioCandidate;
import com.audiopile.core.model.ProviderTrack;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
/**
 * Builds audio search queries for a Track and ranks the search results (audio candidates). It is
 * responsible for the matching policy only: title/artist word coverage, rejecting unwanted versions
 * such as live or remix, and a duration tolerance. It performs no I/O.
 */
public final class AudioMatcher {
    private static final Set<String> VERSIONS = Set.of(
            "live", "remix", "cover", "karaoke", "slowed", "reverb", "instrumental");

    private static final long LONGEST_SONG_SECONDS = 15 * 60;

    private AudioMatcher() {}

    /**
     * Builds the search text for words typed by the user. It asks for official audio, the same wording the
     * second download attempt uses, so the artist's own recording is usually listed first.
     */
    public static String typedQuery(String text) {
        return text.strip() + " official audio";
    }

    /**
     * Orders typed-search results, keeping the search engine's own order. Results that are another version
     * (live, remix, ...) the user did not type, or longer than 15 minutes, move after the rest; live broadcasts,
     * which report no duration, are dropped. Returns at most {@code limit} results.
     */
    public static List<AudioCandidate> songsFirst(String text, List<AudioCandidate> candidates, int limit) {
        Set<String> typed = words(text);
        return candidates.stream()
                .filter(candidate -> candidate.durationSeconds() > 0)
                .sorted(Comparator.comparing(candidate -> candidate.durationSeconds() > LONGEST_SONG_SECONDS
                        || words(candidate.title()).stream()
                                .anyMatch(word -> VERSIONS.contains(word) && !typed.contains(word))))
                .limit(limit).toList();
    }

    /**
     * Builds the audio search text for a search variant: 0 is "title artist", 1 appends "official audio",
     * and 2 or more strips bracketed suffixes from the title and appends "audio". Later variants are
     * progressively looser so a retry after NO_MATCH searches differently.
     */
    public static String query(ProviderTrack track, int variant) {
        if (variant == 1) {
            return (track.title() + " " + track.artist()).strip() + " official audio";
        }
        if (variant >= 2) {
            return (track.title().replaceAll("\\([^)]*\\)|\\[[^]]*]", "").strip()
                    + " " + track.artist() + " audio").strip();
        }
        return (track.title() + " " + track.artist()).strip();
    }

    /**
     * Picks the best candidate for a track, skipping already-excluded URLs. Variant 0 accepts the first
     * remaining result unscored (the search engine's own ranking); later variants also drop results
     * that need authentication and keep only those {@code score} accepts, choosing the highest score.
     * Returns {@code null} when nothing qualifies.
     */
    public static AudioCandidate choose(
            ProviderTrack track, List<AudioCandidate> candidates, int variant, Set<String> excluded) {
        return candidates.stream()
                .filter(candidate -> !excluded.contains(candidate.url()))
                .filter(candidate -> variant == 0 || !Set.of(
                        "private", "premium_only", "subscriber_only", "needs_auth")
                        .contains(candidate.availability()))
                .filter(candidate -> variant == 0 || score(track, candidate) >= 0)
                .max(Comparator.comparingDouble(candidate -> variant == 0 ? 0 : score(track, candidate)))
                .orElse(null);
    }

    /**
     * Scores a candidate against the wanted track, or returns -1 to reject it. Rejects when title word
     * coverage is under 0.75, artist coverage (channel plus title words) is under 0.6, the candidate
     * carries a version word (live, remix, ...) the track did not ask for or lacks one it did, or the
     * duration differs by more than max(10s, 15%). Accepted scores add small bonuses for
     * "official"/"audio"/"topic" markers.
     */
    private static double score(ProviderTrack track, AudioCandidate candidate) {
        String matchingTitle = track.title()
                .replaceAll("(?i)[(\\[]\\s*(?:feat\\.?|ft\\.?|from)\\b.*?[)\\]]", "")
                .replaceAll("(?i)\\b(?:feat\\.?|ft\\.?)\\s+.*$", "");
        Set<String> title = words(matchingTitle);
        Set<String> artist = words(track.artist());
        Set<String> foundTitle = words(candidate.title());
        Set<String> foundArtist = words(candidate.channel());
        foundArtist.addAll(foundTitle);
        double titleMatch = coverage(title, foundTitle);
        double artistMatch = artist.isEmpty() ? 1 : coverage(artist, foundArtist);
        Set<String> unexpected = new HashSet<>(foundTitle);
        unexpected.retainAll(VERSIONS);
        unexpected.removeAll(title);
        unexpected.removeAll(artist);
        Set<String> requested = new HashSet<>(title);
        requested.retainAll(VERSIONS);
        if (titleMatch < 0.75 || artistMatch < 0.6 || !unexpected.isEmpty()
                || !foundTitle.containsAll(requested)) {
            return -1;
        }
        if (track.durationSeconds() > 0 && candidate.durationSeconds() > 0
                && Math.abs(track.durationSeconds() - candidate.durationSeconds())
                > Math.max(10, track.durationSeconds() * 0.15)) {
            return -1;
        }
        return titleMatch + artistMatch + (foundArtist.contains("official") ? 0.1 : 0)
                + (foundTitle.contains("audio") || foundArtist.contains("topic") ? 0.2 : 0);
    }

    /** Splits text into a set of lower-cased letter/digit words, dropping empties and punctuation. */
    private static Set<String> words(String text) {
        Set<String> words = new HashSet<>(Arrays.asList(
                String.valueOf(text).toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}_]+")));
        words.remove("");
        return words;
    }

    /** Returns the fraction of expected words present in found (0 when nothing is expected). */
    private static double coverage(Set<String> expected, Set<String> found) {
        if (expected.isEmpty()) {
            return 0;
        }
        long matching = expected.stream().filter(found::contains).count();
        return (double) matching / expected.size();
    }
}
