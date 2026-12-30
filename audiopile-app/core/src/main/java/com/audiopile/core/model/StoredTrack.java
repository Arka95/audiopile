package com.audiopile.core.model;

import com.audiopile.core.model.ProviderTrack;
/**
 * One occurrence of a track in a stored playlist, with its resumable download checkpoint.
 *
 * <p>Immutable; the transition methods return updated copies. The checkpoint ({@code status},
 * {@code attemptRunId}, {@code attempts}, {@code localPath}) lets an interrupted import resume without
 * re-downloading finished audio or exceeding the attempt budget.
 *
 * @param key unique occurrence key in the store, so a track listed twice in a playlist has two keys
 * @param playlistUrl URL of the owning {@link StoredPlaylist}
 * @param track provider metadata of the track
 * @param youtubeUrl address the audio was or will be downloaded from (saved name), empty if not chosen yet
 * @param localPath location of the downloaded audio in the library, empty until downloaded
 * @param status one of {@link #PENDING}, {@link #DOWNLOADED} or {@link #FAILED}
 * @param errorCode short failure code when failed, empty otherwise
 * @param returnCode exit code of the failed download process, -1 when not applicable
 * @param attemptRunId ID of the workflow run that made the latest attempt, empty if none
 * @param attempts attempts made under that run
 * @param published whether the track has been written into the playlist file
 * @param sourceProfile playlist URL this occurrence was imported under; defaults to {@code playlistUrl} and is kept as-is when stores merge
 */
public record StoredTrack(
        String key, String playlistUrl, ProviderTrack track, String youtubeUrl,
        String localPath, String status, String errorCode, int returnCode,
        String attemptRunId, int attempts, boolean published, String sourceProfile) {
    public static final String PENDING = "pending";
    public static final String DOWNLOADED = "downloaded";
    public static final String FAILED = "failed";

    /** Creates a track whose source profile defaults to its own playlist URL. */
    public StoredTrack(String key, String playlistUrl, ProviderTrack track, String youtubeUrl,
            String localPath, String status, String errorCode, int returnCode,
            String attemptRunId, int attempts, boolean published) {
        this(key, playlistUrl, track, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, published, playlistUrl);
    }

    /** Replaces null optional text fields with empty text. */
    public StoredTrack {
        youtubeUrl = youtubeUrl == null ? "" : youtubeUrl;
        localPath = localPath == null ? "" : localPath;
        errorCode = errorCode == null ? "" : errorCode;
        attemptRunId = attemptRunId == null ? "" : attemptRunId;
        sourceProfile = sourceProfile == null ? "" : sourceProfile;
    }

    /** Creates the initial checkpoint for a newly discovered track: pending, no audio, no attempts. */
    public static StoredTrack pending(String key, String playlistUrl, ProviderTrack track) {
        return new StoredTrack(key, playlistUrl, track, "", "", PENDING, "", -1, "", 0, false);
    }

    /**
     * Checkpoints an attempt before external effects, retaining its workflow run ID. A resumed worker with the
     * same run ID continues the same three-attempt budget (attempts + 1); a new run starts again at 1.
     */
    public StoredTrack beginAttempt(String runId) {
        return new StoredTrack(key, playlistUrl, track, youtubeUrl, localPath, PENDING, "", -1,
                runId, runId.equals(attemptRunId) ? attempts + 1 : 1, published, sourceProfile);
    }

    /** Returns the track as downloaded from {@code url} into {@code path}: status downloaded, error cleared, return code 0 and published reset so the playlist file is rewritten. */
    public StoredTrack completed(String url, String path) {
        return new StoredTrack(key, playlistUrl, track, url, path, DOWNLOADED, "", 0,
                attemptRunId, attempts, false, sourceProfile);
    }

    /** Returns the track marked failed with the given error and process code, keeping any earlier local path and the attempt counters. */
    public StoredTrack failed(String url, String code, int processCode) {
        return new StoredTrack(key, playlistUrl, track, url, localPath, FAILED, code, processCode,
                attemptRunId, attempts, published, sourceProfile);
    }

    public StoredTrack markPublished() {
        return new StoredTrack(key, playlistUrl, track, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, true, sourceProfile);
    }

    /**
     * Returns a copy whose track has the source's cover art references, keeping the audio and recovery
     * checkpoint untouched. A blank reference in {@code source} keeps the one already known for this occurrence.
     */
    public StoredTrack withCoverArt(ProviderTrack source) {
        ProviderTrack updated = track.withCoverArt(
                source.coverArtUrl().isBlank() ? track.coverArtUrl() : source.coverArtUrl(),
                source.playlistCoverArtUrl().isBlank() ? track.playlistCoverArtUrl() : source.playlistCoverArtUrl());
        return new StoredTrack(key, playlistUrl, updated, youtubeUrl, localPath, status, errorCode,
                returnCode, attemptRunId, attempts, published, sourceProfile);
    }
}
