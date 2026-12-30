package com.audiopile.core.model;

/** An audio file already present in the library, with the source URL it was downloaded from. */
public record ExistingAudio(String youtubeUrl, String path) {}
