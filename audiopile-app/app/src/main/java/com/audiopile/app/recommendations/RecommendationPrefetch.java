package com.audiopile.app.recommendations;

import com.audiopile.core.interfaces.ICancellation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

/** Warms only a rendered list using a shared bounded executor; owns no permanent files or playlist mutations. */
public final class RecommendationPrefetch implements AutoCloseable {
    public interface IPreparer {
        void prepare(OnlineTrack track, Control control) throws Exception;
    }

    /** Cancellation belongs to this background consumer, but a surviving explicit consumer protects its producer. */
    public static final class Control implements ICancellation {
        private volatile boolean retired;
        private volatile boolean cancelled;
        private volatile BooleanSupplier shared = () -> false;
        private Runnable cancelOwner;
        private Future<?> future;

        public void protect(BooleanSupplier shared) { this.shared = shared; }

        public void owner(Runnable owner) {
            boolean stop;
            synchronized (this) { cancelOwner = owner; stop = cancelled; }
            if (stop && owner != null) owner.run();
        }

        @Override public void check() throws InterruptedException {
            if (retired && !shared.getAsBoolean()) stop();
            if (cancelled || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        }

        private void retire() {
            retired = true;
            if (!shared.getAsBoolean()) stop();
        }

        private void stop() {
            Runnable owner;
            Future<?> task;
            synchronized (this) { cancelled = true; owner = cancelOwner; task = future; }
            if (owner != null) owner.run();
            if (task != null) task.cancel(true);
        }

        private synchronized void task(Future<?> future) {
            this.future = future;
            if (cancelled) future.cancel(true);
        }
    }

    private final ExecutorService executor;
    private final IPreparer preparer;
    private final Map<OnlineTrack, Task> tasks = new LinkedHashMap<>();
    private List<OnlineTrack> rendered = List.of();
    private long revision = -1;
    private boolean enabled;

    public RecommendationPrefetch(ExecutorService executor, IPreparer preparer) {
        this.executor = executor;
        this.preparer = preparer;
    }

    /** Cancel obsolete rows immediately without starting replacements before their views have rendered. */
    public void retain(List<OnlineTrack> visible) {
        List<Task> obsolete = new ArrayList<>();
        synchronized (this) {
            tasks.entrySet().removeIf(entry -> {
                if (visible.contains(entry.getKey())) return false;
                obsolete.add(entry.getValue());
                return true;
            });
        }
        obsolete.forEach(task -> task.control.retire());
    }

    /** Admit the displayed list once per revision, reusing active work and retrying failed rows only on change. */
    public void rendered(boolean enabled, List<OnlineTrack> visible, long revision) {
        List<OnlineTrack> selected = enabled
                ? visible.stream().distinct().limit(RecommendationSettings.MAX_COUNT).toList() : List.of();
        synchronized (this) {
            if (this.enabled == enabled && this.revision == revision && rendered.equals(selected)) return;
            this.enabled = enabled;
            this.revision = revision;
            rendered = selected;
        }
        retain(selected);
        synchronized (this) {
            for (OnlineTrack track : selected) {
                Task existing = tasks.get(track);
                if (existing != null && (!existing.finished || existing.successful)) continue;
                Task task = new Task();
                tasks.put(track, task);
                task.control.task(executor.submit(() -> {
                    try {
                        task.control.check();
                        preparer.prepare(track, task.control);
                        task.successful = true;
                    } catch (Exception unavailable) {
                        // Explicit preview/add remains the recovery path; rendering must never fail or retry-loop.
                    } finally { task.finished = true; }
                }));
            }
        }
    }

    @Override public void close() {
        rendered(false, List.of(), revision + 1);
    }

    private static final class Task {
        final Control control = new Control();
        volatile boolean finished;
        volatile boolean successful;
    }
}
