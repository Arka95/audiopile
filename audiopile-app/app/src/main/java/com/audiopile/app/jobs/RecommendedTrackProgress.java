package com.audiopile.app.jobs;

import java.util.function.IntConsumer;

/** Bounds and coalesces downloader percent callbacks before publishing durable UI/notification updates. */
final class RecommendedTrackProgress implements IntConsumer {
    private final IntConsumer publish;
    private int previous = Integer.MIN_VALUE;

    RecommendedTrackProgress(IntConsumer publish) {
        this.publish = publish;
    }

    /** Publish each changed percentage, including resets when the downloader changes transfer attempts. */
    @Override public synchronized void accept(int percent) {
        int bounded = Math.max(-1, Math.min(100, percent));
        if (bounded == previous) return;
        previous = bounded;
        publish.accept(bounded);
    }
}
