package com.audiopile.app.importing;

import java.util.LinkedHashMap;
import java.util.Map;

/** Per-workflow wall time and accumulated action spans without media, URLs or arguments. */
public final class ImportMetrics {
    public interface Operation<T> { T run() throws Exception; }
    private final String runId;
    private final long started = System.nanoTime();
    private final Map<String, Long> spans = new LinkedHashMap<>();

    public ImportMetrics(String runId) {
        this.runId = runId;
    }

    public <T> T measure(String action, Operation<T> operation) throws Exception {
        long start = System.nanoTime();
        try {
            return operation.run();
        } finally {
            synchronized (spans) {
                spans.merge(action, (System.nanoTime() - start) / 1000000, Long::sum);
            }
        }
    }

    public String runId() { return runId; }
    public long wallMillis() { return (System.nanoTime() - started) / 1000000; }
    public Map<String, Long> spans() {
        synchronized (spans) { return Map.copyOf(spans); }
    }
}
