package com.audiopile.core.staging;

import com.audiopile.core.interfaces.IImportStaging;
import com.audiopile.core.model.ProviderPlaylist;
import com.audiopile.core.model.ProviderTrack;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * In-memory {@link IImportStaging}, used when the database staging developer option is off. It keeps the
 * parsed playlists of each job in plain maps, so a job's staged data disappears with the process, and follows
 * exactly the same contract as the SQL-backed staging. All methods are synchronized, so the staging can be
 * shared between the job's threads.
 */
public final class MemoryImportStaging implements IImportStaging {
    /** One staged link: its summary row and, unless it failed, the playlist itself. */
    private record Entry(PlaylistRow row, ProviderPlaylist playlist) {}

    /** Everything staged for one job: its start time and its links ordered by ordinal. */
    private record Job(long startedAtMillis, TreeMap<Integer, Entry> entries) {}

    private final Map<String, Job> jobs = new HashMap<>();

    /** {@inheritDoc} Registering the same job id again keeps its existing rows and start time. */
    @Override public synchronized void begin(String jobId, long startedAtMillis) {
        jobs.putIfAbsent(jobId, new Job(startedAtMillis, new TreeMap<>()));
    }

    /** {@inheritDoc} Fails with an {@link IOException} when the job was never begun, like the SQL staging. */
    @Override public synchronized void putPlaylist(String jobId, int ordinal, ProviderPlaylist playlist,
            long parseMillis) throws IOException {
        job(jobId).entries().put(ordinal, new Entry(new PlaylistRow(ordinal, playlist.url(), playlist.name(), "",
                parseMillis, playlist.tracks().size()), playlist));
    }

    /** {@inheritDoc} */
    @Override public synchronized void putFailure(String jobId, int ordinal, String url, long parseMillis,
            String failureCode) throws IOException {
        if (failureCode.isEmpty()) throw new IllegalArgumentException("A failure needs a failure code.");
        job(jobId).entries().put(ordinal, new Entry(new PlaylistRow(ordinal, url, "", failureCode, parseMillis, 0), null));
    }

    /** {@inheritDoc} */
    @Override public synchronized List<PlaylistRow> playlists(String jobId) {
        Job job = jobs.get(jobId);
        return job == null ? List.of() : job.entries().values().stream().map(Entry::row).toList();
    }

    /** {@inheritDoc} */
    @Override public synchronized ProviderPlaylist playlist(String jobId, int ordinal) {
        Job job = jobs.get(jobId);
        Entry entry = job == null ? null : job.entries().get(ordinal);
        return entry == null ? null : entry.playlist();
    }

    /**
     * {@inheritDoc} Builds a sorted identity-to-playlists index over the job's playlists on every call, which is
     * adequate because this staging only serves jobs whose Tracks fit in memory anyway.
     */
    @Override public synchronized List<StagedIdentity> identities(String jobId, String afterIdentity, int limit) {
        Job job = jobs.get(jobId);
        if (job == null) return List.of();
        TreeMap<String, Set<String>> urlsByIdentity = new TreeMap<>();
        for (Entry entry : job.entries().values()) {
            if (entry.playlist() == null) continue;
            for (ProviderTrack track : entry.playlist().tracks()) {
                urlsByIdentity.computeIfAbsent(track.identity(), ignored -> new LinkedHashSet<>())
                        .add(entry.row().url());
            }
        }
        List<StagedIdentity> page = new ArrayList<>();
        for (Map.Entry<String, Set<String>> found : urlsByIdentity.tailMap(afterIdentity, false).entrySet()) {
            if (page.size() >= limit) break;
            page.add(new StagedIdentity(found.getKey(), new ArrayList<>(found.getValue())));
        }
        return page;
    }

    /** {@inheritDoc} */
    @Override public synchronized void deleteJob(String jobId) {
        jobs.remove(jobId);
    }

    /** {@inheritDoc} */
    @Override public synchronized List<String> deleteJobsStartedBefore(long cutoffMillis) {
        List<String> stale = jobs.entrySet().stream()
                .filter(job -> job.getValue().startedAtMillis() < cutoffMillis).map(Map.Entry::getKey).toList();
        stale.forEach(jobs::remove);
        return stale;
    }

    /** Drops everything the staging holds. */
    @Override public synchronized void close() {
        jobs.clear();
    }

    /** Returns the registered job or fails the write, so rows can never exist without their job. */
    private Job job(String jobId) throws IOException {
        Job job = jobs.get(jobId);
        if (job == null) throw new IOException("The staging job was not begun.");
        return job;
    }
}
