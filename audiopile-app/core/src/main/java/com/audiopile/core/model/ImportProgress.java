package com.audiopile.core.model;

/**
 * A snapshot of one import: the current stage, running counts and the track being processed. A job that imports
 * several playlists also reports how many of its playlists have ended.
 *
 * @param stage short stage name for display, such as reading the playlist or downloading
 * @param playlistName name of the playlist being imported
 * @param total number of tracks in the playlist (the Tracks of all read playlists for a multi-playlist job), or 0 while still unknown
 * @param completed tracks finished so far, whether downloaded, reused or failed
 * @param downloaded tracks newly downloaded in this import
 * @param reused tracks skipped because matching audio already existed
 * @param failed tracks that could not be downloaded
 * @param title title of the track currently being processed, or empty between tracks
 * @param attempt download attempt number for that track, starting at 1, or 0 when the Track is not being downloaded
 * @param percent overall progress from 0 to 100
 * @param playlistsFinished playlists of a multi-playlist job that have ended, published or failed; 0 for one playlist
 * @param playlistsTotal playlists the multi-playlist job covers; 0 for one playlist
 */
public record ImportProgress(
        String stage, String playlistName, int total, int completed,
        int downloaded, int reused, int failed, String title, int attempt, int percent,
        int playlistsFinished, int playlistsTotal) {

    /** A snapshot of a single-playlist import, which has no playlist counts. */
    public ImportProgress(String stage, String playlistName, int total, int completed,
            int downloaded, int reused, int failed, String title, int attempt, int percent) {
        this(stage, playlistName, total, completed, downloaded, reused, failed, title, attempt, percent, 0, 0);
    }
}