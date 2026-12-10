package com.audiopile.app.recommendations;

import com.audiopile.app.importing.SongRetryHandler;

/** Bounds native recommendation transfers to three, reserving capacity and admission priority for user actions. */
final class RecommendationTransferSlots {
    private static final int CAPACITY = 3;
    private static final int BACKGROUND_CAPACITY = 2;
    private int active;
    private int backgroundActive;
    private int explicitWaiting;

    /** Wait interruptibly for a transfer slot; cached and coalesced consumers never need one. */
    synchronized Lease enter(boolean background, SongRetryHandler.Cancellation stop) throws Exception {
        if (!background) explicitWaiting++;
        try {
            while (true) {
                stop.check();
                if (active < CAPACITY && (!background
                        || backgroundActive < BACKGROUND_CAPACITY && explicitWaiting == 0)) {
                    active++;
                    if (background) backgroundActive++;
                    return new Lease(background);
                }
                wait(100);
            }
        } finally {
            if (!background) explicitWaiting--;
            notifyAll();
        }
    }

    final class Lease implements AutoCloseable {
        private final boolean background;
        private boolean closed;
        Lease(boolean background) { this.background = background; }
        @Override public void close() {
            synchronized (RecommendationTransferSlots.this) {
                if (closed) return;
                closed = true;
                active--;
                if (background) backgroundActive--;
                RecommendationTransferSlots.this.notifyAll();
            }
        }
    }
}
