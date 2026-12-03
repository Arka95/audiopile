package com.audiopile.app.ui.playback;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.audiopile.app.ui.common.TapFeedback;
import com.google.android.material.color.MaterialColors;

import java.util.HashSet;
import java.util.Set;

/** Adds lifted long-press dragging and left-swipe removal to playback queue rows. */
final class PlaybackQueueGestures extends ItemTouchHelper.SimpleCallback {
    interface Actions {
        boolean canDrag();
        void gesturing(boolean active);
        boolean move(int from, int to);
        void remove(int position);
    }

    private final Actions actions;
    private final Paint background = new Paint();
    private final Drawable removeIcon;
    private final Set<RecyclerView.ViewHolder> activeRows = new HashSet<>();

    PlaybackQueueGestures(RecyclerView list, Actions actions) {
        super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, ItemTouchHelper.LEFT);
        this.actions = actions;
        removeIcon = AppCompatResources.getDrawable(list.getContext(), R.drawable.ic_delete);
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
            holder.itemView.animate().translationZ(8f * holder.itemView.getResources()
                    .getDisplayMetrics().density).setDuration(120).start();
        }
    }

    @Override public void clearView(@NonNull RecyclerView list, @NonNull RecyclerView.ViewHolder holder) {
        super.clearView(list, holder);
        holder.itemView.animate().translationZ(0f).setDuration(120).start();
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
        if (state == ItemTouchHelper.ACTION_STATE_SWIPE && dx < 0) {
            var row = holder.itemView;
            background.setColor(MaterialColors.getColor(list, com.google.android.material.R.attr.colorError));
            int saved = canvas.save();
            canvas.clipRect(row.getRight() + dx, row.getTop(), row.getRight(), row.getBottom());
            canvas.drawRect(row.getLeft(), row.getTop(), row.getRight(), row.getBottom(), background);
            if (removeIcon != null) {
                int size = Math.round(24 * list.getResources().getDisplayMetrics().density);
                int left = row.getRight() - 2 * size;
                int top = row.getTop() + (row.getHeight() - size) / 2;
                removeIcon.setTint(MaterialColors.getColor(list, com.google.android.material.R.attr.colorOnError));
                removeIcon.setBounds(left, top, left + size, top + size);
                removeIcon.draw(canvas);
            }
            canvas.restoreToCount(saved);
        }
        super.onChildDraw(canvas, list, holder, dx, dy, state, active);
    }
}
