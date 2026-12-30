package com.audiopile.app.ui.playback;

import java.util.Objects;

/** Coordinates favourite requests on the UI thread and rejects results for superseded selections. */
final class FavouriteRequestTracker {
    record Selection(String root, String path) {}
    record Request(Selection selection, long generation) {}

    private Selection selection;
    private long generation;
    private boolean requested;
    private long retryAfter;

    /** Select a track and invalidate earlier requests when its path or library changes. */
    boolean select(String root, String path) {
        Selection next = path == null ? null : new Selection(root, path);
        if (Objects.equals(selection, next)) return false;
        selection = next;
        generation++;
        requested = false;
        retryAfter = 0;
        return true;
    }

    /** Start at most one lookup per selection, respecting the retry deadline after a failure. */
    Request beginLookup(long now) {
        if (selection == null || requested || now < retryAfter) return null;
        requested = true;
        return new Request(selection, ++generation);
    }

    /** Supersede an earlier lookup before publishing a toggle result for the selected track. */
    Request beginToggle(String root, String path) {
        if (selection == null || !selection.equals(new Selection(root, path)) || !requested) return null;
        return new Request(selection, ++generation);
    }

    /** Allow an immediate lookup after another screen changes this selected track's membership. */
    boolean refresh(String root, String path) {
        if (selection == null || !selection.equals(new Selection(root, path))) return false;
        generation++;
        requested = false;
        retryAfter = 0;
        return true;
    }

    boolean complete(Request request) {
        if (!isCurrent(request)) return false;
        requested = true;
        retryAfter = 0;
        return true;
    }

    boolean fail(Request request, long now, long retryDelay) {
        if (!isCurrent(request)) return false;
        requested = false;
        retryAfter = now + retryDelay;
        return true;
    }

    private boolean isCurrent(Request request) {
        return generation == request.generation() && Objects.equals(selection, request.selection());
    }
}
