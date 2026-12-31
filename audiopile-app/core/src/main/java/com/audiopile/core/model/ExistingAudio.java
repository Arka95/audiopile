package com.audiopile.core.model;

/**
 * An audio file already present in the library, with the source URL it was downloaded from.
 *
 * @param youtubeUrl source address recorded when the audio was saved (saved name; the field is kept for existing data)
 * @param path location of the audio file in the library, as the host's root understands it
 */
public record ExistingAudio(String youtubeUrl, String path) {}
