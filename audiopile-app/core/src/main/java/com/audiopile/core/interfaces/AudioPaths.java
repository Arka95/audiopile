package com.audiopile.core.interfaces;

/**
 * The single owner of the audio path convention {@code ../Music/<folder>/<file>} used across hosts and core.
 *
 * <p>An audio path is how playlists (M3U files in {@code Playlists}) refer to an audio file in {@code Music},
 * always with {@code /} separators. Pure string helpers; nothing here touches the file system.
 */
public final class AudioPaths {
    public static final String PREFIX = "../" + ILibraryRoot.MUSIC + "/";

    private AudioPaths() {}

    /** Builds an audio path by prepending {@link #PREFIX}; the argument must already use {@code /} and be relative to Music. */
    public static String of(String musicRelative) {
        return PREFIX + musicRelative;
    }

    /** Case-insensitive prefix test, so paths written by tools that changed the folder's letter case still count as audio paths. */
    public static boolean isAudioPath(String path) {
        return path.regionMatches(true, 0, PREFIX, 0, PREFIX.length());
    }

    /** Drops the prefix by length without re-checking it, giving the Music-relative part; the caller checks {@link #isAudioPath} first. */
    public static String stripPrefix(String audioPath) {
        return audioPath.substring(PREFIX.length());
    }
}
