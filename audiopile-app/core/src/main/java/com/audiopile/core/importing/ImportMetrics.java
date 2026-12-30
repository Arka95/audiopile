package com.audiopile.core.importing;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
/** Per-workflow wall time and accumulated action spans without media, URLs or arguments. */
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

    public ImportMetrics(String runId) {
        this(runId, ignored -> {});
    }

    public ImportMetrics(String runId, Consumer<Event> listener) {
        this.runId = runId;
        this.listener = listener;
    }

    /** Record successful and failed stage durations, including work running in parallel.
     * Best-effort lifecycle events identify an unfinished stage without logging its arguments.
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

    /** Time storage operations while preserving their IOException-based public contract. */
    public <T> T measureIo(String action, IIoOperation<T> operation) throws IOException {
        try {
            return measure(action, operation);
        } catch (IOException | RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IOException("The measured storage operation failed.", failure);
        }
    }

    public String runId() { return runId; }
    public long wallMillis() { return (System.nanoTime() - started) / 1000000; }
    public Map<String, Long> spans() {
        Map<String, Long> result = new LinkedHashMap<>();
        snapshot().stages().forEach((name, stage) -> result.put(name, stage.totalMillis()));
        return Map.copyOf(result);
    }

    public Snapshot snapshot() {
        synchronized (stages) { return new Snapshot(runId, wallMillis(), stages); }
    }

    private void emit(Event event) {
        try { listener.accept(event); }
        catch (RuntimeException ignored) { /* Diagnostics cannot change the operation outcome. */ }
    }
}
