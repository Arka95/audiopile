package com.audiopile.core.model;

/**
 * A snapshot of one playlist import: the current stage, running counts and the track being processed.
 *
 * @param stage short stage name for display, such as reading the playlist or downloading
 * @param playlistName name of the playlist being imported
 * @param total number of tracks in the playlist, or 0 while still unknown
 * @param completed tracks finished so far, whether downloaded, reused or failed
 * @param downloaded tracks newly downloaded in this import
 * @param reused tracks skipped because matching audio already existed
 * @param failed tracks that could not be downloaded
 * @param title title of the track currently being processed, or empty between tracks
 * @param attempt download attempt number for that track, starting at 1
 * @param percent overall progress from 0 to 100
 */
public record ImportProgress(
        String stage, String playlistName, int total, int completed,
        int downloaded, int reused, int failed, String title, int attempt, int percent) {}
