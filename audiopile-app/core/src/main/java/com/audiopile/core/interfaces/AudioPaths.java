package com.audiopile.core.interfaces;

/** The single owner of the audio path convention {@code ../Music/<folder>/<file>} used across hosts and core. */
public final class AudioPaths {
    public static final String PREFIX = "../" + ILibraryRoot.MUSIC + "/";

    private AudioPaths() {}

    /** The audio path of a file given relative to the {@code Music} folder, with {@code /} separators. */
    public static String of(String musicRelative) {
        return PREFIX + musicRelative;
    }

    /** Whether the path starts with {@link #PREFIX}, ignoring letter case. */
    public static boolean isAudioPath(String path) {
        return path.regionMatches(true, 0, PREFIX, 0, PREFIX.length());
    }

    /** The part of an audio path after {@link #PREFIX}; the caller checks {@link #isAudioPath} first. */
    public static String stripPrefix(String audioPath) {
        return audioPath.substring(PREFIX.length());
    }
}
