package com.audiopile.core.model;
/**
 * One search result considered as the audio for a track.
 *
 * <p>Carries enough metadata (channel, duration, availability) for a downloader to pick the same recording
 * rather than an arbitrary video, e.g. a lyric video or a live take.
 *
 * @param url address of the result on the audio source
 * @param title result title as shown by the source
 * @param channel uploader or channel name
 * @param durationSeconds length in seconds, or a negative value when unknown
 * @param availability source-reported availability text, for example whether the result can be played
 */
public record AudioCandidate(String url, String title, String channel, long durationSeconds, String availability) {}
