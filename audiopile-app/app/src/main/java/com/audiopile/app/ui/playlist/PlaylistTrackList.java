package com.audiopile.app.ui.playlist;

import com.audiopile.core.model.PlaylistEntry;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Keeps local track order and the playing occurrence stable across refreshes and drag moves. */
final class PlaylistTrackList {
    private final List<PlaylistEntry> entries = new ArrayList<>();
    private String playingPath;
    private String playingId;
    private int playingPosition = -1;
    private int playingOccurrence;

    /** Replace file-backed entries and relocate the same playing path/duplicate occurrence.
     * Missing tracks clear the visible highlight without selecting an unrelated row.
     */
    public void submit(List<PlaylistEntry> updated) {
        entries.clear();
        entries.addAll(updated);
        playingPosition = findPlaying();
    }

    /** Select one occurrence from the current playback item, retaining local drag adjustments.
     * Repeated player ticks do not reset a row that was moved while its track kept playing.
     */
    public int setPlaying(String path, String mediaId, int occurrence) {
        if (!Objects.equals(path, playingPath) || !Objects.equals(mediaId, playingId)) {
            playingPath = path;
            playingId = mediaId;
            playingOccurrence = occurrence;
            playingPosition = findPlaying();
        }
        return playingPosition;
    }

    /** Move rather than swap rows so intermediate tracks retain their relative order.
     * The playing index follows its occurrence, including moves across repeated paths.
     */
    public boolean move(int from, int to) {
        if (!containsPosition(from) || !containsPosition(to) || from == to) return false;
        entries.add(to, entries.remove(from));
        if (playingPosition == from) playingPosition = to;
        else if (from < playingPosition && to >= playingPosition) playingPosition--;
        else if (from > playingPosition && to <= playingPosition) playingPosition++;
        if (playingPosition >= 0) {
            playingOccurrence = 0;
            for (int index = 0; index < playingPosition; index++) {
                if (entries.get(index).getPath().equals(playingPath)) playingOccurrence++;
            }
        }
        return true;
    }

    public List<PlaylistEntry> snapshot() { return List.copyOf(entries); }
    public PlaylistEntry get(int position) { return entries.get(position); }
    public int size() { return entries.size(); }
    public int playingPosition() { return playingPosition; }
    public boolean containsPosition(int position) { return position >= 0 && position < entries.size(); }

    private int findPlaying() {
        int first = -1;
        int occurrence = 0;
        for (int index = 0; index < entries.size(); index++) {
            if (!entries.get(index).getPath().equals(playingPath)) continue;
            if (first < 0) first = index;
            if (occurrence++ == playingOccurrence) return index;
        }
        return first;
    }
}
