package com.audiopile.app.data.catalog;

import com.audiopile.app.importing.RemoteTrack;

/** One playlist occurrence, including resumable per-job attempts and download attribution. */
public record CatalogSong(
        String key, String playlistUrl, RemoteTrack track, String youtubeUrl,
        String localPath, String status, String errorCode, int returnCode,
        String attemptRunId, int attempts, boolean published, String sourceProfile) {
    public static final String PENDING = "pending";
    public static final String DOWNLOADED = "downloaded";
    public static final String FAILED = "failed";

    public CatalogSong(String key, String playlistUrl, RemoteTrack track, String youtubeUrl,
            String localPath, String status, String errorCode, int returnCode,
            String attemptRunId, int attempts, boolean published) {
        this(key, playlistUrl, track, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, published, playlistUrl);
    }

    public CatalogSong {
        youtubeUrl = youtubeUrl == null ? "" : youtubeUrl;
        localPath = localPath == null ? "" : localPath;
        errorCode = errorCode == null ? "" : errorCode;
        attemptRunId = attemptRunId == null ? "" : attemptRunId;
        sourceProfile = sourceProfile == null ? "" : sourceProfile;
    }

    public static CatalogSong pending(String key, String playlistUrl, RemoteTrack track) {
        return new CatalogSong(key, playlistUrl, track, "", "", PENDING, "", -1, "", 0, false);
    }

    /** Checkpoint an attempt before external effects, retaining its workflow run ID.
     * Resumed workers share the same three-attempt budget; new jobs start a new budget.
     */
    public CatalogSong beginAttempt(String runId) {
        return new CatalogSong(key, playlistUrl, track, youtubeUrl, localPath, PENDING, "", -1,
                runId, runId.equals(attemptRunId) ? attempts + 1 : 1, published, sourceProfile);
    }

    public CatalogSong completed(String url, String path) {
        return new CatalogSong(key, playlistUrl, track, url, path, DOWNLOADED, "", 0,
                attemptRunId, attempts, false, sourceProfile);
    }

    public CatalogSong failed(String url, String code, int processCode) {
        return new CatalogSong(key, playlistUrl, track, url, localPath, FAILED, code, processCode,
                attemptRunId, attempts, published, sourceProfile);
    }

    public CatalogSong markPublished() {
        return new CatalogSong(key, playlistUrl, track, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, true, sourceProfile);
    }

    /** Retain source membership while clearing a deliberately deleted local download.
     * A later explicit sync can download and publish this occurrence again.
     */
    public CatalogSong withoutAudio() {
        return new CatalogSong(key, playlistUrl, track, youtubeUrl, "", PENDING, "", -1,
                "", 0, false, sourceProfile);
    }

    /** Refresh artwork references without resetting the saved audio or recovery checkpoint.
     * Empty source fields retain previously discovered artwork for this same occurrence.
     */
    public CatalogSong withArtwork(RemoteTrack source) {
        RemoteTrack updated = track.withArtwork(
                source.artworkUrl().isBlank() ? track.artworkUrl() : source.artworkUrl(),
                source.playlistArtworkUrl().isBlank() ? track.playlistArtworkUrl() : source.playlistArtworkUrl());
        return new CatalogSong(key, playlistUrl, updated, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, published, sourceProfile);
    }
}
