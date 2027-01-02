package com.audiopile.core.stats;

/**
 * Lifecycle state of one import job in the performance stats. A job is {@link #RUNNING} while it works and ends
 * in exactly one other state; {@link #ABANDONED} is assigned later by recovery to a job whose process died
 * without finishing it.
 */
public enum JobStatus {
    /** The job started and has not finished. */
    RUNNING,
    /** Every playlist parsed and every Track was downloaded or reused. */
    COMPLETED,
    /** The job finished, but at least one playlist failed to parse or at least one Track failed to download. */
    PARTIAL,
    /** The job stopped on an unexpected failure; its full trace is stored. */
    FAILED,
    /** The user cancelled the job. */
    CANCELLED,
    /** The job was still RUNNING long after it started, so a later job marked it as dead. */
    ABANDONED
}
