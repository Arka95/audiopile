package com.audiopile.core.importing;

import com.audiopile.core.model.AudioCandidate;
import com.audiopile.core.model.ProviderTrack;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
/** Java counterpart to Python's ranked audio fallback and version/duration checks. */
public final class AudioMatcher {
    private static final Set<String> VERSIONS = Set.of(
            "live", "remix", "cover", "karaoke", "slowed", "reverb", "instrumental");

    private AudioMatcher() {}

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

    private static Set<String> words(String text) {
        Set<String> words = new HashSet<>(Arrays.asList(
                String.valueOf(text).toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}_]+")));
        words.remove("");
        return words;
    }

    private static double coverage(Set<String> expected, Set<String> found) {
        if (expected.isEmpty()) {
            return 0;
        }
        long matching = expected.stream().filter(found::contains).count();
        return (double) matching / expected.size();
    }
}
