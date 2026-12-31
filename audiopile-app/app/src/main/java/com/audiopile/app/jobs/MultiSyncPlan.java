package com.audiopile.app.jobs;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Decides which stored remote playlists the all-playlists sync takes on, so it never repeats work that a
 * single-playlist job already holds.
 *
 * <p>The sync reads every stored link when it starts; a link that has its own unfinished job (the import of one
 * playlist from the {@code +} dialog, a share or a per-playlist Sync) is left to that job, which mirrors how the
 * earlier one-job-per-playlist Sync skipped playlists that were already queued. Pure logic, tested on the JVM.
 */
final class MultiSyncPlan {
    private MultiSyncPlan() {}

    /**
     * Returns the stored links without their own unfinished job, in stored order and without duplicates.
     *
     * @param stored the links of all stored remote playlists
     * @param activeSources the links of unfinished jobs as {@link ImportJobs#pendingSources} reports them; the
     *     {@link ImportJobs#ALL_SOURCES} marker of a sync-all job matches no link and is ignored
     */
    static List<String> linksToSync(List<String> stored, Set<String> activeSources) {
        Set<String> links = new LinkedHashSet<>(stored);
        links.removeAll(activeSources);
        return List.copyOf(links);
    }
}
