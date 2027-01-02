package com.audiopile.app.ui.home;

import android.graphics.Rect;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.ui.common.InteractionMotion;
import com.audiopile.app.ui.common.TapFeedback;
import com.google.android.material.card.MaterialCardView;

/** Moves a held playlist row up and down inside the list, scrolls the page near its top and bottom
 * edges, and reports the playlist it is dropped on.
 */
final class PlaylistMergeDrag extends RecyclerView.SimpleOnItemTouchListener {
    /** Receives the list positions of the dropped playlist and the one under it. */
    interface IDropListener {
        void onDrop(int source, int target);
    }

    private static final float DRAG_ALPHA = 0.75f;
    private static final int EDGE_DP = 88;
    private static final int MAX_SPEED_DP = 900;
    private static final float MAX_FRAME_SECONDS = 0.05f;

    private final NestedScrollView page;
    private final RecyclerView list;
    private final IDropListener listener;
    private final float density;
    private final int touchSlop;
    private final Runnable frame = this::onFrame;
    private final int[] location = new int[2];
    private final Rect bounds = new Rect();

    private View row;
    private View target;
    private boolean touching;
    private float fingerY;
    private float startY;
    private float grabOffset;
    private float unscrolled;
    private long lastFrame;

    PlaylistMergeDrag(NestedScrollView page, RecyclerView list, IDropListener listener) {
        this.page = page;
        this.list = list;
        this.listener = listener;
        density = list.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(list.getContext()).getScaledTouchSlop();
        list.addOnItemTouchListener(this);
    }

    /** Picks up a row that is being held. The page and pull-to-refresh stop reacting to the finger
     * until it is lifted. Returns false for a long press made without a finger, as TalkBack can do.
     */
    boolean start(View held) {
        if (!touching) return false;
        cancel();
        row = held;
        startY = fingerY;
        grabOffset = fingerY - screenY(list) - row.getTop();
        unscrolled = 0;
        lastFrame = System.nanoTime();
        list.getParent().requestDisallowInterceptTouchEvent(true);
        TapFeedback.heavy(row);
        row.setAlpha(DRAG_ALPHA);
        InteractionMotion.drag(row, true);
        list.postOnAnimation(frame);
        return true;
    }

    /** Puts the row back in its place without merging. */
    void cancel() {
        if (row != null) settle();
    }

    /** Clears drag styling from a view the list is about to reuse, ending the drag if it was the held row. */
    void onRowRecycled(View view) {
        if (view == row) cancel();
        if (view == target) setTarget(null);
        InteractionMotion.reset(view);
        view.setTranslationY(0f);
        view.setAlpha(1f);
    }

    @Override public boolean onInterceptTouchEvent(@NonNull RecyclerView view, @NonNull MotionEvent event) {
        boolean dragging = row != null;
        onTouchEvent(view, event);
        return dragging;
    }

    /** Follows the finger and finishes the drag when it is lifted. Lifting the first of several
     * fingers cancels, because the row would otherwise jump to another finger.
     */
    @Override public void onTouchEvent(@NonNull RecyclerView view, @NonNull MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                cancel();
                touching = true;
                fingerY = event.getRawY();
            }
            case MotionEvent.ACTION_MOVE -> {
                fingerY = event.getRawY();
                if (row != null) place();
            }
            case MotionEvent.ACTION_UP -> {
                touching = false;
                if (row != null) drop();
            }
            case MotionEvent.ACTION_POINTER_UP -> {
                if (event.getActionIndex() == 0) cancel();
            }
            case MotionEvent.ACTION_CANCEL -> {
                touching = false;
                cancel();
            }
            default -> { }
        }
    }

    /** Returns the row to its place, then reports the two playlists when it was over another one. */
    private void drop() {
        int source = list.getChildAdapterPosition(row);
        int destination = target == null ? RecyclerView.NO_POSITION : list.getChildAdapterPosition(target);
        if (target != null) TapFeedback.tick(target);
        settle();
        if (source != RecyclerView.NO_POSITION && destination != RecyclerView.NO_POSITION) {
            listener.onDrop(source, destination);
        }
    }

    private void settle() {
        list.removeCallbacks(frame);
        setTarget(null);
        View released = row;
        row = null;
        released.animate().translationY(0f).alpha(1f);
        InteractionMotion.drag(released, false);
    }

    /** Scrolls the page while the finger is near an edge, keeping the row under the finger. */
    private void onFrame() {
        if (row == null) return;
        long now = System.nanoTime();
        float seconds = Math.min(MAX_FRAME_SECONDS, (now - lastFrame) / 1_000_000_000f);
        lastFrame = now;
        int top = screenY(page);
        float speed = scrollSpeed(fingerY, startY, touchSlop, top, top + page.getHeight(), EDGE_DP * density);
        unscrolled = speed == 0 ? 0 : unscrolled + speed * MAX_SPEED_DP * density * seconds;
        int distance = (int) unscrolled;
        unscrolled -= distance;
        if (distance != 0) page.scrollBy(0, distance);
        place();
        list.postOnAnimation(frame);
    }

    /** Moves the row to the finger, within both the list and its visible part, and marks what is under it. */
    private void place() {
        int listTop = screenY(list);
        int visibleTop = screenY(page) - listTop;
        float top = rowTop(fingerY - listTop - grabOffset, row.getHeight(), list.getHeight(),
                visibleTop, visibleTop + page.getHeight());
        row.setTranslationY(top - row.getTop());
        setTarget(rowAt(Math.round(top + row.getHeight() / 2f)));
    }

    /** Finds the other playlist whose slot contains the given height, or null over the held row's own slot. */
    @Nullable private View rowAt(int y) {
        for (int index = 0; index < list.getChildCount(); index++) {
            View child = list.getChildAt(index);
            list.getDecoratedBoundsWithMargins(child, bounds);
            if (y >= bounds.top && y < bounds.bottom) return child == row ? null : child;
        }
        return null;
    }

    private void setTarget(@Nullable View next) {
        if (next == target) return;
        outline(target, false);
        target = next;
        outline(target, true);
        if (target != null) TapFeedback.tick(target);
    }

    private void outline(@Nullable View view, boolean shown) {
        if (!(view instanceof MaterialCardView card)) return;
        card.setHovered(shown);
        card.setStrokeColor(card.getContext().getColor(R.color.audiopile_now_playing_border));
        card.setStrokeWidth(shown ? Math.round(2 * density) : 0);
    }

    private int screenY(View view) {
        view.getLocationOnScreen(location);
        return location[1];
    }

    /** Scroll speed from -1 (up) to 1 (down), growing as the finger nears or passes an edge.
     * A row picked up near an edge scrolls only once it is dragged towards that edge.
     */
    static float scrollSpeed(float finger, float start, float slop, float top, float bottom, float edge) {
        if (finger > start + slop && finger > bottom - edge) return Math.min(1f, (finger - bottom + edge) / edge);
        if (finger < start - slop && finger < top + edge) return Math.max(-1f, (finger - top - edge) / edge);
        return 0f;
    }

    /** Limits a row's top so the whole row stays inside the list and the visible part of the page. */
    static float rowTop(float wanted, int rowHeight, int listHeight, int visibleTop, int visibleBottom) {
        int highest = Math.max(0, visibleTop);
        int lowest = Math.min(listHeight, visibleBottom) - rowHeight;
        return Math.max(highest, Math.min(lowest, wanted));
    }
}
