package com.audiopile.core.importing;

import com.audiopile.core.interfaces.ICancellation;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
/**
 * Runs download tasks on a bounded thread pool with a rolling window: as soon as one task finishes
 * the next is submitted. It is responsible for parallelism limits, failure and cancellation
 * propagation, and for ensuring all tasks have stopped before the caller finalizes shared files.
 */
public final class DownloadBatches {
    public static final int HARD_MAX = 10;
    public static final int DEFAULT_PARALLEL = 3;
    private static final long CANCELLATION_POLL_MILLIS = 250;
    public interface IOperation<T> { void run(T item) throws Exception; }
    private DownloadBatches() {}

    /** Clamps the requested parallelism into the range 1 to {@code HARD_MAX}. */
    public static int limit(int requested) {
        return Math.max(1, Math.min(HARD_MAX, requested));
    }

    /**
     * Runs every item with at most {@code limit(requested)} concurrent tasks, submitting a new item
     * each time one completes. The first task failure is rethrown. {@code cancellation} is checked several
     * times a second while tasks run, so a stop request is noticed even when every task is blocked. On any
     * failure or stop the {@code cancel} hook ends blocked work, the pool is shut down now, and all threads
     * are joined (uninterruptibly, restoring the interrupt flag) before this method returns, so store and
     * playlist finalization never races a running task.
     */
    public static <T> void run(List<T> items, int requested, IOperation<T> operation,
            ICancellation cancellation, Runnable cancel) throws Exception {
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
                    awaitNext(completed, cancellation).get();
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

    /** Waits for the next finished task, checking {@code cancellation} between short waits; it throws once a stop was requested. */
    private static Future<Void> awaitNext(ExecutorCompletionService<Void> completed, ICancellation cancellation)
            throws InterruptedException {
        while (true) {
            Future<Void> next = completed.poll(CANCELLATION_POLL_MILLIS, TimeUnit.MILLISECONDS);
            if (next != null) return next;
            cancellation.check();
        }
    }
}
