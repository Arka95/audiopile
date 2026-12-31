package com.audiopile.core.enrichment;

import com.audiopile.core.enrichment.IMetadataSource.Album;
import com.audiopile.core.enrichment.IMetadataSource.Recording;
import com.audiopile.core.enrichment.IMetadataSource.Release;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Decides which searches describe an audio and which answer is certainly the same audio.
 *
 * <p>A recording is accepted only when its title, an artist, its version words and, when both are known, its length
 * agree. Anything less certain is rejected, because a wrong album or cover is worse than a missing one.
 */
final class MetadataMatcher {
    /** One reading of an audio's title and artists; {@code versions} are the version words in its full title. */
    record Reading(String title, List<String> artists, Set<String> versions) {}

    private static final int MAX_READINGS = 3;
    private static final int MAX_ARTISTS = 3;
    private static final List<String> TYPES = List.of("album", "ep", "single");
    private static final String VARIOUS = TitleReader.key("Various Artists");

    private MetadataMatcher() {}

    /**
     * Lists the readings to try, most likely first: the title and artist as given, both ways round of an
     * "Artist - Title" name, and a "Title | Film | Artist" name with its later parts as artists.
     */
    static List<Reading> readings(String title, String artist) {
        Set<String> versions = TitleReader.versions(title);
        String[] parts = title.split("\\s*\\|+\\s*", 2);
        String name = parts[0].isBlank() ? title : parts[0];
        List<Reading> readings = new ArrayList<>();
        add(readings, name, artist, versions);
        String[] sides = name.split("\\s+[-\u2013\u2014]\\s+", 2);
        if (sides.length == 2) {
            add(readings, sides[1], sides[0], versions);
            add(readings, sides[0], sides[1], versions);
        }
        if (parts.length == 2) add(readings, name, parts[1], versions);
        return readings.subList(0, Math.min(MAX_READINGS, readings.size()));
    }

    /** Adds a reading unless it has no usable title or artist. */
    private static void add(List<Reading> readings, String title, String artist, Set<String> versions) {
        String cleaned = TitleReader.cleaned(title);
        List<String> artists = TitleReader.artists(artist);
        if (TitleReader.key(cleaned).isEmpty() || artists.isEmpty()) return;
        readings.add(new Reading(cleaned, artists.subList(0, Math.min(MAX_ARTISTS, artists.size())), versions));
    }

    /**
     * Returns the release to take details from: a full album before an EP or single, then the earliest, then one
     * credited to the audio's own artist. When the audio names an album, a release with that title comes first.
     * Null when no recording certainly matches.
     */
    static Release best(Reading reading, long millis, String album, List<Recording> recordings) {
        List<Release> releases = new ArrayList<>();
        for (Recording recording : recordings) {
            if (!matches(reading, millis, recording)) continue;
            for (Release release : recording.releases()) if (usable(release, reading.versions())) releases.add(release);
        }
        Set<String> artists = artistKeys(reading.artists());
        return releases.stream().min(Comparator
                .comparing((Release release) -> album.isBlank() || !sameAlbum(album, release.title()))
                .thenComparing(release -> TYPES.indexOf(release.type().toLowerCase(Locale.ROOT)))
                .thenComparing(release -> release.date().isBlank() ? "9999" : release.date())
                .thenComparing(release -> !artists.contains(TitleReader.artistKey(release.artist())))).orElse(null);
    }

    /** Whether title, artist, version words and length all agree. */
    private static boolean matches(Reading reading, long millis, Recording recording) {
        if (!TitleReader.key(TitleReader.cleaned(recording.title())).equals(TitleReader.key(reading.title()))) return false;
        if (!TitleReader.versions(recording.title() + " " + recording.note()).equals(reading.versions())) return false;
        if (millis > 0 && recording.millis() > 0
                && Math.abs(millis - recording.millis()) > Math.max(5_000, millis * 3 / 100)) return false;
        Set<String> credited = artistKeys(recording.artists());
        credited.retainAll(artistKeys(reading.artists()));
        return !credited.isEmpty();
    }

    /** Whether a release is an official album, EP or single, leaving out compilations and other versions. */
    private static boolean usable(Release release, Set<String> versions) {
        if (!release.status().isBlank() && !release.status().equalsIgnoreCase("Official")) return false;
        if (release.groupId().isBlank() || release.title().isBlank()
                || !TYPES.contains(release.type().toLowerCase(Locale.ROOT))) return false;
        boolean soundtrack = false;
        for (String type : release.otherTypes()) {
            String name = type.toLowerCase(Locale.ROOT);
            if (name.equals("soundtrack")) soundtrack = true;
            else if (!Set.of("live", "remix", "demo").contains(name) || !versions.contains(name)) return false;
        }
        return soundtrack || !isVarious(release.artist());
    }

    /** Whether two album names are the same apart from bracketed additions such as "(Deluxe Edition)". */
    static boolean sameAlbum(String first, String second) {
        String plain = withoutBrackets(first);
        return !plain.isEmpty() && plain.equals(withoutBrackets(second));
    }

    /** Whether the artist is the name used for releases by many artists. */
    static boolean isVarious(String artist) { return TitleReader.key(artist).equals(VARIOUS); }

    /**
     * Returns the album's most voted genre, using the artist's votes to settle a tie, or the artist's most voted genre
     * when the album has none. Each word starts with a capital; empty when no genre is known.
     */
    static String genre(Album album) {
        Map<String, Integer> genres = !album.genres().isEmpty() ? album.genres()
                : isVarious(album.artist()) ? Map.of() : album.artistGenres();
        String name = genres.keySet().stream().min(Comparator
                .comparing((String genre) -> -genres.get(genre))
                .thenComparing(genre -> -album.artistGenres().getOrDefault(genre, 0))
                .thenComparing(Comparator.naturalOrder())).orElse("");
        StringBuilder shown = new StringBuilder();
        for (int index = 0; index < name.length(); index++) {
            boolean first = index == 0 || " -&/".indexOf(name.charAt(index - 1)) >= 0;
            shown.append(first ? Character.toUpperCase(name.charAt(index)) : name.charAt(index));
        }
        return shown.toString();
    }

    /** Reduces artist names to comparable keys in a new, changeable set. */
    private static Set<String> artistKeys(List<String> artists) {
        return artists.stream().map(TitleReader::artistKey).filter(key -> !key.isEmpty())
                .collect(Collectors.toCollection(java.util.HashSet::new));
    }

    private static String withoutBrackets(String album) {
        return TitleReader.key(album.replaceAll("\\([^)]*\\)|\\[[^\\]]*\\]", " "));
    }
}
