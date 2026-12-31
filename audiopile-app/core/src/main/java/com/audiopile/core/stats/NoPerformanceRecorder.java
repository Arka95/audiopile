package com.audiopile.core.stats;

import java.util.List;

/**
 * The {@link IPerformanceRecorder} used when the performance stats developer option is off: it records nothing
 * and, because it never touches a database, the stats database is not even opened.
 */
public final class NoPerformanceRecorder implements IPerformanceRecorder {
    /** The shared instance; the recorder holds no state. */
    public static final NoPerformanceRecorder INSTANCE = new NoPerformanceRecorder();

    private NoPerformanceRecorder() {}

    @Override public void jobStarted(String jobId, long startedAtMillis) {}
    @Override public void downloadFinished(String jobId, DownloadTiming timing) {}
    @Override public void jobFinished(JobPerformanceRecord record) {}
    @Override public List<String> abandonStale(long startedBeforeMillis) { return List.of(); }
    @Override public void close() {}
}
