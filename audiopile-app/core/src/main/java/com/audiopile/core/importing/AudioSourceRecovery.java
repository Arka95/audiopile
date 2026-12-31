package com.audiopile.core.importing;

import com.audiopile.core.interfaces.IAudioDownloader;
import com.audiopile.core.model.ProviderTrack;
import java.util.HashSet;
import java.util.Set;
/**
 * The mutable state of one Track's download retries: which source URL is in use, which search variant comes next,
 * which URLs are excluded, and whether the next download must start fresh.
 *
 * <p>Shared by every retry loop (playlist downloads and single-Track downloads) so a refused stream link (HTTP 403),
 * a sign-in demand or an invalid file is recovered the same way everywhere. One instance serves one Track occurrence
 * and is used by one thread at a time.
 */
final class AudioSourceRecovery {
    /** Looks up a source URL for the given search variant, never returning one of the excluded URLs. */
    interface ISearch { String find(int variant, Set<String> excluded) throws Exception; }

    private final Set<String> excluded = new HashSet<>();
    private final Set<String> retriedWithNewLink = new HashSet<>();
    private String url;
    private int variant;
    private boolean fresh;

    /** Starts with a known source URL, or with a blank one when the first attempt must search. */
    AudioSourceRecovery(String url) {
        this.url = url == null ? "" : url;
    }

    /** The source URL in use, blank while none has been found yet. */
    String url() { return url; }

    /** Whether the next download must discard earlier output instead of resuming it. */
    boolean fresh() { return fresh; }

    /** Returns the source URL, running {@code search} with the current variant and exclusions only while none is known. */
    String resolve(ISearch search) throws Exception {
        if (url.isBlank()) url = search.find(variant, Set.copyOf(excluded));
        return url;
    }

    /**
     * Prepares the next attempt for the strategy chosen by the retry handler. AUDIO_SEARCH moves to the next search
     * variant (dropping and excluding the URL when the source demanded sign-in). NEW_STREAM_LINK handles a refused
     * stream link (HTTP 403): the first refusal keeps the URL so the downloader extracts a new link for the same
     * video; a second refusal for the same URL excludes it and searches another video. FRESH_DOWNLOAD quarantines
     * the invalid source and forces a fresh download, and BACKOFF just waits. Returns false when retrying cannot
     * help (untitled Track in a search, nothing to quarantine).
     */
    boolean recover(DownloadRetryHandler.Strategy strategy, ImportFailure failure, ProviderTrack track,
            IAudioDownloader downloader) throws Exception {
        if (strategy == DownloadRetryHandler.Strategy.AUDIO_SEARCH) {
            if (track.title().isBlank()) return false;
            if (failure.code() == ImportFailure.Code.AUTH_REQUIRED && !url.isBlank()) {
                excluded.add(url);
                url = "";
                fresh = false;
            }
            variant++;
            return true;
        }
        if (strategy == DownloadRetryHandler.Strategy.NEW_STREAM_LINK) {
            if (!url.isBlank() && retriedWithNewLink.add(url)) return true;
            if (track.title().isBlank()) return false;
            if (!url.isBlank()) excluded.add(url);
            url = "";
            fresh = false;
            variant++;
            return true;
        }
        if (strategy == DownloadRetryHandler.Strategy.FRESH_DOWNLOAD) {
            fresh = downloader.quarantineInvalidSource();
            return fresh;
        }
        return strategy == DownloadRetryHandler.Strategy.BACKOFF;
    }
}
