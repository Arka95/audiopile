package com.audiopile.app.ui.common;

import com.audiopile.app.data.model.LibraryTrack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Builds stable artist, album and genre groups from the existing indexed library snapshot. */
public final class LibraryGroups {
    public enum Kind { ARTISTS, ALBUMS, GENRES }
    public record Key(String name, String albumArtist) {}
    public record Group(Key key, String name, String artist, List<LibraryTrack> tracks) {}

    private LibraryGroups() {}

    /** Group metadata case-insensitively while retaining display spelling and track order.
     * Album identity includes its album artist, falling back to the track artist.
     */
    public static List<Group> groups(List<LibraryTrack> tracks, Kind kind) {
        Map<Key, List<LibraryTrack>> grouped = new LinkedHashMap<>();
        for (LibraryTrack track : tracks) {
            grouped.computeIfAbsent(key(track, kind), ignored -> new ArrayList<>()).add(track);
        }
        return grouped.entrySet().stream().map(entry -> {
            LibraryTrack first = entry.getValue().get(0);
            return new Group(entry.getKey(), name(first, kind),
                    kind == Kind.ALBUMS ? albumArtist(first) : "", List.copyOf(entry.getValue()));
        }).sorted(Comparator.comparing(Group::name, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(Group::artist, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    /** Match a saved group identity without depending on list positions or localized labels.
     * Empty metadata remains a real group for the UI's Unknown artist/album/genre labels.
     */
    public static Key key(LibraryTrack track, Kind kind) {
        return new Key(normalize(name(track, kind)),
                kind == Kind.ALBUMS ? normalize(albumArtist(track)) : "");
    }

    public static String name(LibraryTrack track, Kind kind) {
        return switch (kind) {
            case ARTISTS -> track.getArtist().strip();
            case ALBUMS -> track.getAlbum().strip();
            case GENRES -> track.getGenre().strip();
        };
    }

    private static String albumArtist(LibraryTrack track) {
        return (track.getAlbumArtist().isBlank() ? track.getArtist() : track.getAlbumArtist()).strip();
    }

    private static String normalize(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }
}
