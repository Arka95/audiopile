package com.audiopile.core.importing;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
/**
 * Collects wall time and per-stage timing (calls, failures, total millis) for one import workflow
 * run, plus optional start/finish events for live diagnostics. It records only stage names and
 * durations, never Audio, URLs or arguments, and is safe to use from parallel download threads.
 */
public final class ImportMetrics {
    public interface IOperation<T> { T run() throws Exception; }
    public interface IIoOperation<T> extends IOperation<T> { @Override T run() throws IOException; }
    public record Stage(long calls, long failures, long totalMillis) {}
    public record Snapshot(String runId, long wallMillis, Map<String, Stage> stages) {
        public Snapshot { stages = Map.copyOf(stages); }
    }
    public record Event(String runId, String stage, boolean started, long elapsedMillis, boolean failed) {}
    private final String runId;
    private final long started = System.nanoTime();
    private final Map<String, Stage> stages = new LinkedHashMap<>();
    private final Consumer<Event> listener;

    /** Creates metrics for a run with no event listener. */
    public ImportMetrics(String runId) {
        this(runId, ignored -> {});
    }

    /** Creates metrics for a run whose start/finish events are sent to {@code listener} (best effort). */
    public ImportMetrics(String runId, Consumer<Event> listener) {
        this.runId = runId;
        this.listener = listener;
    }

    /**
     * Runs the operation between a start and a finish event and adds its elapsed time to the named
     * stage in a {@code finally} block, so failed attempts are counted too. Concurrent calls
     * accumulate into the same stage, so stage totals can exceed wall time.
     */
    public <T> T measure(String action, IOperation<T> operation) throws Exception {
        long start = System.nanoTime();
        emit(new Event(runId, action, true, 0, false));
        boolean failed = true;
        try {
            T value = operation.run();
            failed = false;
            return value;
        } finally {
            long elapsed = (System.nanoTime() - start) / 1000000;
            synchronized (stages) {
                Stage previous = stages.getOrDefault(action, new Stage(0, 0, 0));
                stages.put(action, new Stage(previous.calls() + 1, previous.failures() + (failed ? 1 : 0),
                        previous.totalMillis() + elapsed));
            }
            emit(new Event(runId, action, false, elapsed, failed));
        }
    }

    /**
     * Same timing as {@code measure} for Store and file operations; checked exceptions other than
     * IOException are wrapped in IOException so callers keep an IOException-only signature.
     */
    public <T> T measureIo(String action, IIoOperation<T> operation) throws IOException {
        try {
            return measure(action, operation);
        } catch (IOException | RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IOException("The measured storage operation failed.", failure);
        }
    }

    /** Returns the identifier that scopes this run's metrics and per-Track attempt checkpoints. */
    public String runId() { return runId; }
    /** Returns milliseconds elapsed since this object was created (the whole workflow's wall time). */
    public long wallMillis() { return (System.nanoTime() - started) / 1000000; }
    /** Returns an immutable stage-name to total-milliseconds view of the current snapshot. */
    Map<String, Long> spans() {
        Map<String, Long> result = new LinkedHashMap<>();
        snapshot().stages().forEach((name, stage) -> result.put(name, stage.totalMillis()));
        return Map.copyOf(result);
    }

    /** Returns a consistent copy of the run id, wall time and stage totals, taken under the stage lock. */
    public Snapshot snapshot() {
        synchronized (stages) { return new Snapshot(runId, wallMillis(), stages); }
    }

    /** Delivers an event to the listener, swallowing runtime errors so diagnostics never alter the outcome. */
    private void emit(Event event) {
        try { listener.accept(event); }
        catch (RuntimeException ignored) { /* Diagnostics cannot change the operation outcome. */ }
    }
}
