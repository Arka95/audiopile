package com.audiopile.core.enrichment;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * How many audio files ended with each outcome. {@code stopped} is the reason a run ended early, or null when every
 * audio was handled; the counts then cover only the audio handled before the stop.
 */
public record EnrichmentReport(Map<Outcome, Integer> counts, SourceUnavailableException.Reason stopped) {
    /** What happened to one audio file. */
    public enum Outcome { FILLED, COMPLETE, NOT_FOUND, UNSUPPORTED, FAILED }

    /** Copies the counts, so the report cannot change later. */
    public EnrichmentReport {
        Map<Outcome, Integer> copy = new EnumMap<>(Outcome.class);
        copy.putAll(counts);
        counts = Collections.unmodifiableMap(copy);
    }

    /** Adds the counts of an earlier part of the same playlist and keeps this part's reason for stopping. */
    public EnrichmentReport plus(Map<Outcome, Integer> earlier) {
        Map<Outcome, Integer> sum = new EnumMap<>(Outcome.class);
        sum.putAll(counts);
        earlier.forEach((outcome, count) -> sum.merge(outcome, count, Integer::sum));
        return new EnrichmentReport(sum, stopped);
    }

    /** Returns how many audio files had this outcome. */
    public int count(Outcome outcome) { return counts.getOrDefault(outcome, 0); }
}
