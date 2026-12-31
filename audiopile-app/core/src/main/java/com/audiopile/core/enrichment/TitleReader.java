package com.audiopile.core.enrichment;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads titles and artist names the way uploaders write them, so they can be compared with catalogue names. */
final class TitleReader {
    /** Words naming a different version of a song. */
    private static final Set<String> VERSIONS = Set.of("remix", "lofi", "live", "acoustic", "slowed", "reverb",
            "karaoke", "instrumental", "cover", "unplugged", "demo", "spedup", "mashup", "reprise", "nightcore", "8d");
    /** Words in brackets that say nothing about which song it is. */
    private static final Set<String> NOISE = Set.of("official", "video", "audio", "music", "lyric", "lyrics", "lyrical",
            "hd", "hq", "4k", "full", "song", "visualizer", "visualiser", "remaster", "remastered", "version", "edit",
            "mix", "original", "radio", "explicit", "clean", "album", "single", "new", "and", "with");
    private static final Pattern BRACKETS = Pattern.compile("\\(([^()]*)\\)|\\[([^\\[\\]]*)\\]");
    private static final Pattern GUEST = Pattern.compile("(?i)\\s(?:feat\\.?|ft\\.?|featuring)\\s.*$");
    private static final Pattern FILM = Pattern.compile("(?i)\\s+[-\u2013\u2014]\\s+from\\s.*$");
    private static final Pattern ENDING = Pattern.compile("(?i)[\\s\\-|:,]+(?:official (?:music |lyric |lyrical |hd )?"
            + "(?:video|audio)(?: song)?|(?:full |lyrical |lyric )?video song|full (?:song|video|audio)"
            + "|lyric(?:al)? video|lyrics|lyrical|hd|hq|4k)\\s*$");
    private static final Pattern ARTIST_BREAK = Pattern.compile("(?i)\\s*[,;&/|]\\s*|\\s+(?:x|feat\\.?|ft\\.?|featuring)\\s+");

    private TitleReader() {}

    /** Removes guests, film names, noise in brackets and endings such as "official video", keeping at least one word. */
    static String cleaned(String title) {
        Matcher brackets = BRACKETS.matcher(title);
        StringBuilder kept = new StringBuilder();
        int end = 0;
        while (brackets.find()) {
            String inside = brackets.group(1) == null ? brackets.group(2) : brackets.group(1);
            kept.append(title, end, brackets.start()).append(isNoise(inside) ? " " : brackets.group());
            end = brackets.end();
        }
        String result = kept.append(title.substring(end)).toString();
        result = FILM.matcher(GUEST.matcher(result).replaceFirst("")).replaceFirst("");
        for (String shorter = ENDING.matcher(result).replaceFirst(""); !shorter.equals(result);
                shorter = ENDING.matcher(result).replaceFirst("")) {
            if (key(shorter).isEmpty()) break;
            result = shorter;
        }
        result = result.replaceAll("\\s+", " ").strip();
        return key(result).isEmpty() ? title.strip() : result;
    }

    /** Whether a bracketed part names guests, a film or a producer, or holds only noise, version words and years. */
    private static boolean isNoise(String inside) {
        List<String> words = words(inside);
        if (words.isEmpty()) return true;
        if (Set.of("feat", "ft", "featuring", "from", "prod").contains(words.get(0))) return true;
        return words.stream().allMatch(word -> NOISE.contains(word) || VERSIONS.contains(word)
                || word.matches("(?:19|20)\\d\\d|\\d+kbps"));
    }

    /** Returns the version words found in the text. */
    static Set<String> versions(String text) {
        Set<String> found = new TreeSet<>(words(text));
        found.retainAll(VERSIONS);
        return found;
    }

    /** Splits text into lower-case words, writing "lo-fi" and "sped up" as one word each. */
    private static List<String> words(String text) {
        String joined = text.toLowerCase(Locale.ROOT).replaceAll("\\blo[- ]fi\\b", "lofi")
                .replaceAll("\\bsped[- ]up\\b", "spedup");
        List<String> words = new ArrayList<>(List.of(joined.split("[^\\p{L}\\p{M}\\p{N}]+")));
        words.remove("");
        return words;
    }

    /** Reduces a name to lower-case letters and digits without accents, so spelling differences do not matter. */
    static String key(String name) {
        return Normalizer.normalize(name.toLowerCase(Locale.ROOT).replace("&", "and"), Normalizer.Form.NFKD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "").replaceAll("[^\\p{L}\\p{M}\\p{N}]+", "");
    }

    /** Reduces an artist name like {@link #key}, also ignoring a leading "The" and channel endings. */
    static String artistKey(String artist) {
        String name = artist.strip().replaceFirst("(?i)\\s+-\\s+topic$", "").replaceFirst("(?i)vevo$", "")
                .replaceFirst("(?i)^the\\s+", "");
        return key(name);
    }

    /** Lists the artist text as a whole and then each artist named in it, without repeats or unknown names. */
    static List<String> artists(String text) {
        Map<String, String> names = new LinkedHashMap<>();
        List<String> all = new ArrayList<>(List.of(text));
        all.addAll(List.of(ARTIST_BREAK.split(text)));
        for (String name : all) {
            String shown = name.strip().replaceFirst("(?i)\\s+-\\s+topic$", "").replaceFirst("(?i)vevo$", "").strip();
            String key = artistKey(name);
            if (!key.isEmpty() && !key.equals("unknown") && !key.equals("unknownartist")) names.putIfAbsent(key, shown);
        }
        return List.copyOf(names.values());
    }
}
