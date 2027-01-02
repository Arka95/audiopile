package com.audiopile.core.stats;

import java.util.List;

/**
 * Where an import job reports its performance: when it starts, each finished download attempt, and its final
 * summary, plus recovery of jobs that died while running. Recording is strictly best effort: no method may
 * throw, so a stats problem can never change the outcome of the job. Implemented by {@link PerformanceStatsStore}
 * (SQL database) and {@link NoPerformanceRecorder} (used when the developer option is off, which opens no
 * database). Methods may be called from several threads.
 */
public interface IPerformanceRecorder extends AutoCloseable {
    /** Stores a RUNNING row for the job. */
    void jobStarted(String jobId, long startedAtMillis);

    /** Stores the timing of one finished download attempt of the job. */
    void downloadFinished(String jobId, DownloadTiming timing);

    /** Replaces the job's row with its final summary and removes data older than the retention period. */
    void jobFinished(JobPerformanceRecord record);

    /**
     * Marks every job still RUNNING that started before {@code startedBeforeMillis} as ABANDONED and returns
     * their ids, so the caller can clean up whatever those jobs left behind.
     */
    List<String> abandonStale(long startedBeforeMillis);

    /** Releases the resources the recorder owns; never throws. */
    @Override void close();
}
