package com.audiopile.core.stats;

/**
 * The performance summary of one import job, stored as a row of {@code job_performance}. A job is first stored
 * as {@link #running} and replaced by the finished record when it ends. All durations are milliseconds and all
 * instants epoch milliseconds.
 *
 * @param playlistsTotal links given to the job, after removing duplicates
 * @param playlistsFailed links that could not be parsed
 * @param parseMillisTotal sum of the per-playlist parse times
 * @param parseMillisAvg {@code parseMillisTotal} divided by {@code playlistsTotal}, 0 when there were none
 * @param downloadMillisTotal sum of the per-playlist download times, which overlap in wall time
 * @param tracksTotal distinct Track identities across all playlists
 * @param downloaded Track occurrences whose Audio was downloaded in this job
 * @param reused Track occurrences satisfied by Audio that already existed or was downloaded for a duplicate
 * @param failed Track occurrences that failed to download
 * @param failure the trace of the failure that ended the job, {@link FailureTrace#NONE} otherwise
 */
public record JobPerformanceRecord(
        String jobId, JobStatus status, long startedAtMillis, long finishedAtMillis, long totalMillis,
        long parseMillisTotal, long parseMillisAvg, int playlistsTotal, int playlistsFailed,
        long downloadMillisTotal, int tracksTotal, int downloaded, int reused, int failed, FailureTrace failure) {
    /** The row stored when a job starts: no measurements yet, no finish time. */
    public static JobPerformanceRecord running(String jobId, long startedAtMillis) {
        return new JobPerformanceRecord(jobId, JobStatus.RUNNING, startedAtMillis, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                FailureTrace.NONE);
    }
}
