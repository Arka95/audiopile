package com.audiopile.core.model;

/** A snapshot of one playlist import: the current stage, running counts and the track being processed. */
public record ImportProgress(
        String stage, String playlistName, int total, int completed,
        int downloaded, int reused, int failed, String title, int attempt, int percent) {}
