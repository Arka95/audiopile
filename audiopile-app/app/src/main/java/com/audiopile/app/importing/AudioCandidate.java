package com.audiopile.app.importing;

/** Search result metadata used to select the same recording rather than an arbitrary video. */
public record AudioCandidate(String url, String title, String channel, long durationSeconds, String availability) {}
