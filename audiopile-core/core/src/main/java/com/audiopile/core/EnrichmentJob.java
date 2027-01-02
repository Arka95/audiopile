package com.audiopile.core;

import com.audiopile.core.downloader.CoverArtFetcher;
import com.audiopile.core.enrichment.EnrichmentReport;
import com.audiopile.core.enrichment.EnrichmentWorkflow;
import com.audiopile.core.enrichment.IAudioDurations;
import com.audiopile.core.enrichment.LibraryAudio;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.locks.Lock;

/**
 * Fills the missing cover, genre, album and album artist of library audio from MusicBrainz and the Cover Art Archive.
 * This is the entry point for hosts; the rules are in {@link EnrichmentWorkflow}.
 */
public final class EnrichmentJob {
    private final ILibraryRoot root;
    private final File workDirectory;
    private final Lock libraryLock;
    private final IAudioDurations durations;
    private final boolean addCovers;

    /**
     * Keeps the host services; no work happens until {@link #run}.
     *
     * @param workDirectory holds fetched covers while the job runs
     * @param libraryLock taken while a file is replaced, so callers must not hold it during the lookups
     * @param addCovers whether missing covers are added; the text details are always filled
     */
    public EnrichmentJob(ILibraryRoot root, File workDirectory, Lock libraryLock, IAudioDurations durations,
            boolean addCovers) {
        this.root = root;
        this.workDirectory = workDirectory;
        this.libraryLock = libraryLock;
        this.durations = durations;
        this.addCovers = addCovers;
    }

    /** Fills each audio in turn and returns the counts; see {@link EnrichmentWorkflow#run}. */
    public EnrichmentReport run(List<LibraryAudio> audio, ICancellation cancellation,
            EnrichmentWorkflow.IProgress progress, ImportMetrics metrics) throws InterruptedException {
        CoverArtFetcher covers = new CoverArtFetcher(workDirectory, cancellation, metrics);
        try {
            return new EnrichmentWorkflow(root, libraryLock, durations, addCovers ? covers::load : null,
                    cancellation, metrics).run(audio, progress);
        } finally {
            try {
                covers.close();
            } catch (IOException kept) {
                // Only temporary covers are left behind; the audio is already handled.
            }
        }
    }
}
