package com.audiopile.app.ui.playback;

import android.graphics.Canvas;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.ui.common.TapFeedback;
import com.audiopile.app.ui.common.InteractionMotion;
import com.audiopile.app.ui.common.SwipeRemovalDecoration;

import java.util.HashSet;
import java.util.Set;

/** Adds lifted long-press dragging and left-swipe removal to playback queue rows. */
final class PlaybackQueueGestures extends ItemTouchHelper.SimpleCallback {
    interface IActions {
        boolean canDrag();
        void gesturing(boolean active);
        boolean move(int from, int to);
        void remove(int position);
    }

    private final IActions actions;
    private final SwipeRemovalDecoration removal;
    private final Set<RecyclerView.ViewHolder> activeRows = new HashSet<>();

    PlaybackQueueGestures(RecyclerView list, IActions actions) {
        super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, ItemTouchHelper.LEFT);
        this.actions = actions;
        removal = new SwipeRemovalDecoration(list.getContext());
        new ItemTouchHelper(this).attachToRecyclerView(list);
    }

    @Override public int getMovementFlags(@NonNull RecyclerView list, @NonNull RecyclerView.ViewHolder holder) {
        if (holder.getBindingAdapterPosition() == RecyclerView.NO_POSITION) return 0;
        return makeMovementFlags(actions.canDrag() ? ItemTouchHelper.UP | ItemTouchHelper.DOWN : 0,
                ItemTouchHelper.LEFT);
    }

    @Override public boolean onMove(@NonNull RecyclerView list, @NonNull RecyclerView.ViewHolder holder,
            @NonNull RecyclerView.ViewHolder target) {
        boolean moved = actions.move(holder.getBindingAdapterPosition(), target.getBindingAdapterPosition());
        if (moved) TapFeedback.tick(holder.itemView);
        return moved;
    }

    @Override public void onSwiped(@NonNull RecyclerView.ViewHolder holder, int direction) {
        TapFeedback.heavy(holder.itemView);
        actions.remove(holder.getBindingAdapterPosition());
        finishGesture(holder);
    }

    @Override public void onSelectedChanged(@Nullable RecyclerView.ViewHolder holder, int state) {
        super.onSelectedChanged(holder, state);
        if (holder != null && state != ItemTouchHelper.ACTION_STATE_IDLE && activeRows.add(holder)) {
            actions.gesturing(true);
        }
        if (holder != null && state == ItemTouchHelper.ACTION_STATE_DRAG) {
            TapFeedback.heavy(holder.itemView);
            InteractionMotion.drag(holder.itemView, true);
        }
    }

    @Override public void clearView(@NonNull RecyclerView list, @NonNull RecyclerView.ViewHolder holder) {
        super.clearView(list, holder);
        InteractionMotion.drag(holder.itemView, false);
        finishGesture(holder);
    }

    private void finishGesture(RecyclerView.ViewHolder holder) {
        if (activeRows.remove(holder) && activeRows.isEmpty()) actions.gesturing(false);
    }

    /** Reveal a delete affordance beneath a left-swiped row.
     * ItemTouchHelper handles row translation, animation and cancellation.
     */
    @Override public void onChildDraw(@NonNull Canvas canvas, @NonNull RecyclerView list,
            @NonNull RecyclerView.ViewHolder holder, float dx, float dy, int state, boolean active) {
        if (state == ItemTouchHelper.ACTION_STATE_SWIPE) removal.draw(canvas, list, holder, dx);
        super.onChildDraw(canvas, list, holder, dx, dy, state, active);
    }
}
