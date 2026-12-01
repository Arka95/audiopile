package com.audiopile.app.importing;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Bounded parallel batches; all tasks stop before their owning workflow can finalize shared files. */
public final class DownloadBatches {
    public static final int HARD_MAX = 10;
    public static final int DEFAULT_PARALLEL = 3;
    public interface Operation<T> { void run(T item) throws Exception; }
    private DownloadBatches() {}

    public static int limit(int requested) {
        return Math.max(1, Math.min(HARD_MAX, requested));
    }

    /** Finish each bounded batch before submitting another, propagating task failures and cancellation.
     * Cancellation stops owned native processes and joins tasks before catalog/playlist finalization.
     */
    public static <T> void run(List<T> items, int requested, Operation<T> operation, Runnable cancel)
            throws Exception {
        if (items.isEmpty()) return;
        int parallel = Math.min(limit(requested), items.size());
        ExecutorService executor = Executors.newFixedThreadPool(parallel);
        boolean success = false;
        try {
            for (int start = 0; start < items.size(); start += parallel) {
                List<Future<?>> batch = new ArrayList<>();
                for (T item : items.subList(start, Math.min(items.size(), start + parallel))) {
                    batch.add(executor.submit(() -> { operation.run(item); return null; }));
                }
                for (Future<?> task : batch) {
                    try {
                        task.get();
                    } catch (ExecutionException exception) {
                        if (exception.getCause() instanceof Exception cause) throw cause;
                        if (exception.getCause() instanceof Error cause) throw cause;
                        throw exception;
                    }
                }
            }
            success = true;
        } finally {
            try {
                if (!success) cancel.run();
            } finally {
                if (success) executor.shutdown(); else executor.shutdownNow();
                boolean interrupted = Thread.interrupted();
                while (!executor.isTerminated()) {
                    try {
                        executor.awaitTermination(1, TimeUnit.SECONDS);
                    } catch (InterruptedException exception) {
                        interrupted = true;
                        executor.shutdownNow();
                    }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }
}
