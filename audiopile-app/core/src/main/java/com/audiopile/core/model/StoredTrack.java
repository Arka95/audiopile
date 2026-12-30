package com.audiopile.core.model;

import com.audiopile.core.model.ProviderTrack;
/** One playlist occurrence, including resumable per-job attempts and download attribution. */
public record StoredTrack(
        String key, String playlistUrl, ProviderTrack track, String youtubeUrl,
        String localPath, String status, String errorCode, int returnCode,
        String attemptRunId, int attempts, boolean published, String sourceProfile) {
    public static final String PENDING = "pending";
    public static final String DOWNLOADED = "downloaded";
    public static final String FAILED = "failed";

    public StoredTrack(String key, String playlistUrl, ProviderTrack track, String youtubeUrl,
            String localPath, String status, String errorCode, int returnCode,
            String attemptRunId, int attempts, boolean published) {
        this(key, playlistUrl, track, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, published, playlistUrl);
    }

    public StoredTrack {
        youtubeUrl = youtubeUrl == null ? "" : youtubeUrl;
        localPath = localPath == null ? "" : localPath;
        errorCode = errorCode == null ? "" : errorCode;
        attemptRunId = attemptRunId == null ? "" : attemptRunId;
        sourceProfile = sourceProfile == null ? "" : sourceProfile;
    }

    public static StoredTrack pending(String key, String playlistUrl, ProviderTrack track) {
        return new StoredTrack(key, playlistUrl, track, "", "", PENDING, "", -1, "", 0, false);
    }

    /** Checkpoint an attempt before external effects, retaining its workflow run ID.
     * Resumed workers share the same three-attempt budget; new jobs start a new budget.
     */
    public StoredTrack beginAttempt(String runId) {
        return new StoredTrack(key, playlistUrl, track, youtubeUrl, localPath, PENDING, "", -1,
                runId, runId.equals(attemptRunId) ? attempts + 1 : 1, published, sourceProfile);
    }

    public StoredTrack completed(String url, String path) {
        return new StoredTrack(key, playlistUrl, track, url, path, DOWNLOADED, "", 0,
                attemptRunId, attempts, false, sourceProfile);
    }

    public StoredTrack failed(String url, String code, int processCode) {
        return new StoredTrack(key, playlistUrl, track, url, localPath, FAILED, code, processCode,
                attemptRunId, attempts, published, sourceProfile);
    }

    public StoredTrack markPublished() {
        return new StoredTrack(key, playlistUrl, track, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, true, sourceProfile);
    }

    /** Refresh cover art references without resetting the saved audio or recovery checkpoint.
     * Empty source fields retain previously discovered cover art for this same occurrence.
     */
    public StoredTrack withCoverArt(ProviderTrack source) {
        ProviderTrack updated = track.withCoverArt(
                source.coverArtUrl().isBlank() ? track.coverArtUrl() : source.coverArtUrl(),
                source.playlistCoverArtUrl().isBlank() ? track.playlistCoverArtUrl() : source.playlistCoverArtUrl());
        return new StoredTrack(key, playlistUrl, updated, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, published, sourceProfile);
    }
}
