package com.audiopile.core.interfaces;

import com.audiopile.core.model.ProviderPlaylist;
import java.io.IOException;
import java.util.List;

/**
 * Temporary holding area for the playlists a multi-playlist import job has read from their providers but not
 * yet stored, so the job can parse every link first, then page through the distinct Tracks without keeping all
 * of them in memory.
 *
 * <p>Rows are scoped by a job id and exist only while that job runs: the job deletes them when it ends, and
 * rows of jobs that died without cleaning up are removed by {@link #deleteJobsStartedBefore}. Implemented by
 * the {@code staging} package (SQL-backed and in-memory). Methods are safe to call from several threads;
 * ordinals are assigned by the caller and order the playlists as the user listed them.
 */
public interface IImportStaging extends AutoCloseable {
    /**
     * One staged playlist's summary.
     *
     * @param ordinal position of the link in the job's list
     * @param failureCode safe failure code when the link could not be parsed, otherwise empty
     * @param parseMillis time spent reading the playlist from its provider
     * @param trackCount number of Tracks staged for it (0 for a failed playlist)
     */
    record PlaylistRow(int ordinal, String url, String name, String failureCode, long parseMillis, int trackCount) {
        /** Whether this link failed to parse and has no staged Tracks. */
        public boolean failed() { return !failureCode.isEmpty(); }
    }

    /**
     * One distinct Track identity together with every playlist it occurs in.
     *
     * @param identity the Track identity (see {@code ProviderTrack.identity()})
     * @param playlistUrls URLs of the staged playlists containing it, in playlist order
     */
    record StagedIdentity(String identity, List<String> playlistUrls) {
        public StagedIdentity { playlistUrls = List.copyOf(playlistUrls); }
    }

    /** Registers the job so stale-job recovery can find its rows; {@code startedAtMillis} is epoch milliseconds. */
    void begin(String jobId, long startedAtMillis) throws IOException;

    /** Stages a successfully parsed playlist with all its Tracks, atomically replacing any earlier row with the same ordinal. */
    void putPlaylist(String jobId, int ordinal, ProviderPlaylist playlist, long parseMillis) throws IOException;

    /** Records that the link at {@code ordinal} failed to parse, with a safe failure code and the time spent. */
    void putFailure(String jobId, int ordinal, String url, long parseMillis, String failureCode) throws IOException;

    /** Returns the summaries of every staged link of the job in ordinal order, failed ones included. */
    List<PlaylistRow> playlists(String jobId) throws IOException;

    /** Returns the staged playlist (metadata and Tracks in provider order), or {@code null} when absent or failed. */
    ProviderPlaylist playlist(String jobId, int ordinal) throws IOException;

    /**
     * Pages through the job's distinct Track identities in ascending identity order.
     *
     * @param afterIdentity exclusive lower bound, or empty text to start at the first identity
     * @param limit maximum number of identities to return, at least 1
     * @return up to {@code limit} identities, each with all its playlists; empty when the pages are exhausted
     */
    List<StagedIdentity> identities(String jobId, String afterIdentity, int limit) throws IOException;

    /** Deletes every row of the job; idempotent. */
    void deleteJob(String jobId) throws IOException;

    /**
     * Deletes the rows of every job started before {@code cutoffMillis} (stale-job recovery) and returns their ids.
     */
    List<String> deleteJobsStartedBefore(long cutoffMillis) throws IOException;

    /** Releases the resources the staging owns; never throws. */
    @Override void close();
}
