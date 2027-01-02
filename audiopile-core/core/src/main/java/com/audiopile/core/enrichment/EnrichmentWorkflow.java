package com.audiopile.core.enrichment;

import com.audiopile.core.enrichment.EnrichmentReport.Outcome;
import com.audiopile.core.importing.ImportMetrics;
import com.audiopile.core.interfaces.ICancellation;
import com.audiopile.core.interfaces.ILibraryRoot;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.Lock;

/**
 * Fills the missing details of a list of audio files, one after another, and counts the outcomes. The run ID is the
 * one of the metrics it is given, and each step is timed there.
 */
public final class EnrichmentWorkflow {
    /** Receives the audio about to be handled and how many of {@code total} are already done. */
    @FunctionalInterface
    public interface IProgress { void update(int done, int total, LibraryAudio audio); }

    private final EnrichAudioAction action;
    private final ICancellation cancellation;

    /** Looks audio up in MusicBrainz; {@code libraryLock} is taken only while a file is replaced. */
    public EnrichmentWorkflow(ILibraryRoot root, Lock libraryLock, IAudioDurations durations, ICoverArtSource covers,
            ICancellation cancellation, ImportMetrics metrics) {
        this(new EnrichAudioAction(root, libraryLock, durations, new MusicBrainzSource(cancellation), covers,
                cancellation, metrics), cancellation);
    }

    /** Test seam: supplies the step run for each audio. */
    EnrichmentWorkflow(EnrichAudioAction action, ICancellation cancellation) {
        this.action = action;
        this.cancellation = cancellation;
    }

    /**
     * Handles each file once, even when it is listed twice. When the catalogue cannot answer, the run ends and the
     * report holds the reason with the counts so far.
     *
     * @throws InterruptedException when cancelled; files already filled stay filled
     */
    public EnrichmentReport run(List<LibraryAudio> audio, IProgress progress) throws InterruptedException {
        Map<String, LibraryAudio> unique = new LinkedHashMap<>();
        for (LibraryAudio item : audio) unique.putIfAbsent(item.path(), item);
        Collection<LibraryAudio> items = unique.values();
        Map<Outcome, Integer> counts = new EnumMap<>(Outcome.class);
        int done = 0;
        for (LibraryAudio item : items) {
            cancellation.check();
            progress.update(done++, items.size(), item);
            try {
                counts.merge(action.run(item), 1, Integer::sum);
            } catch (SourceUnavailableException unavailable) {
                return new EnrichmentReport(counts, unavailable.reason());
            }
        }
        return new EnrichmentReport(counts, null);
    }
}
