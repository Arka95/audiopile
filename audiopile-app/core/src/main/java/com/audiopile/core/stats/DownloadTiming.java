package com.audiopile.core.stats;

/**
 * The timing of one audio download attempt, stored as a row of {@code download_timing}.
 *
 * @param sequence 1-based order in which the attempts finished within the job
 * @param outcome whether the attempt produced a file
 * @param millis time spent in the download call
 * @param attempts the attempt number of this Track's download (1 for the first, 2 for the first retry, and so on)
 * @param errorCode safe lower-case failure code when the attempt failed, otherwise empty
 */
public record DownloadTiming(int sequence, Outcome outcome, long millis, int attempts, String errorCode) {
    /** How one attempt ended. */
    public enum Outcome { DOWNLOADED, FAILED }
}
