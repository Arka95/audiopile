package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
/** Bounded rolling downloads; all tasks stop before their workflow finalizes shared files. */
public final class DownloadBatches {
    public static final int HARD_MAX = 10;
    public static final int DEFAULT_PARALLEL = 3;
    public interface IOperation<T> { void run(T item) throws Exception; }
    private DownloadBatches() {}

    public static int limit(int requested) {
        return Math.max(1, Math.min(HARD_MAX, requested));
    }

    /** Refill each free slot as work completes, propagating task failures and cancellation.
     * Cancellation stops owned native processes and joins tasks before store/playlist finalization.
     */
    public static <T> void run(List<T> items, int requested, IOperation<T> operation, Runnable cancel)
            throws Exception {
        if (items.isEmpty()) return;
        int parallel = Math.min(limit(requested), items.size());
        ExecutorService executor = Executors.newFixedThreadPool(parallel);
        boolean success = false;
        Throwable failure = null;
        try {
            ExecutorCompletionService<Void> completed = new ExecutorCompletionService<>(executor);
            int submitted = 0;
            int finished = 0;
            while (submitted < parallel) {
                T item = items.get(submitted++);
                completed.submit(() -> { operation.run(item); return null; });
            }
            while (finished < items.size()) {
                try {
                    completed.take().get();
                } catch (ExecutionException exception) {
                    if (exception.getCause() instanceof Exception cause) throw cause;
                    if (exception.getCause() instanceof Error cause) throw cause;
                    throw exception;
                }
                finished++;
                if (submitted < items.size()) {
                    T item = items.get(submitted++);
                    completed.submit(() -> { operation.run(item); return null; });
                }
            }
            success = true;
        } catch (Exception | Error error) {
            failure = error;
            throw error;
        } finally {
            try {
                if (!success) {
                    try {
                        cancel.run();
                    } catch (RuntimeException | Error cleanup) {
                        if (failure == null) throw cleanup;
                        failure.addSuppressed(cleanup);
                    }
                }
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
