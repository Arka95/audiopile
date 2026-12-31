package com.audiopile.app.ui.home;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.WorkInfo;

import com.audiopile.app.R;
import com.audiopile.app.jobs.ImportJobs;
import com.google.android.material.color.MaterialColors;

import java.util.function.Predicate;

/** Maps finished-job swipe gestures to record removal or stable-identity retries. */
final class DownloadJobSwipeCallback extends ItemTouchHelper.SimpleCallback {
    private final DownloadJobAdapter adapter;
    private final DownloadJobAdapter.IActions actions;
    private final Predicate<WorkInfo> removable;
    private final Paint background = new Paint();
    private Drawable removeIcon;
    private Drawable retryIcon;

    DownloadJobSwipeCallback(DownloadJobAdapter adapter, DownloadJobAdapter.IActions actions,
            Predicate<WorkInfo> removable) {
        super(0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT);
        this.adapter = adapter;
        this.actions = actions;
        this.removable = removable;
    }

    @Override public int getSwipeDirs(@NonNull RecyclerView recyclerView,
            @NonNull RecyclerView.ViewHolder holder) {
        WorkInfo job = job(holder);
        if (job == null) return 0;
        return (removable.test(job) ? ItemTouchHelper.LEFT : 0)
                | (ImportJobs.canRetry(job) ? ItemTouchHelper.RIGHT : 0);
    }

    @Override public boolean onMove(@NonNull RecyclerView recyclerView,
            @NonNull RecyclerView.ViewHolder holder, @NonNull RecyclerView.ViewHolder target) {
        return false;
    }

    @Override public void onSwiped(@NonNull RecyclerView.ViewHolder holder, int direction) {
        WorkInfo job = job(holder);
        if (job == null) return;
        com.audiopile.app.ui.common.TapFeedback.heavy(holder.itemView);
        if (direction == ItemTouchHelper.LEFT && removable.test(job)) {
            actions.remove(job);
        } else {
            adapter.notifyItemChanged(holder.getBindingAdapterPosition());
            if (direction == ItemTouchHelper.RIGHT && ImportJobs.canRetry(job)) actions.retry(job);
        }
    }

    /** Draw a themed action affordance only in the area exposed by the translated row.
     * ItemTouchHelper owns translation and cleanup; retries explicitly restore the existing row.
     */
    @Override public void onChildDraw(@NonNull Canvas canvas, @NonNull RecyclerView recyclerView,
            @NonNull RecyclerView.ViewHolder holder, float dx, float dy, int state, boolean active) {
        if (dx != 0 && state == ItemTouchHelper.ACTION_STATE_SWIPE) {
            View row = holder.itemView;
            boolean remove = dx < 0;
            int color = remove ? com.google.android.material.R.attr.colorError
                    : com.google.android.material.R.attr.colorPrimary;
            int foreground = remove ? com.google.android.material.R.attr.colorOnError
                    : com.google.android.material.R.attr.colorOnPrimary;
            background.setColor(MaterialColors.getColor(recyclerView, color));
            int saved = canvas.save();
            canvas.clipRect(remove ? row.getRight() + dx : row.getLeft(), row.getTop(),
                    remove ? row.getRight() : row.getLeft() + dx, row.getBottom());
            canvas.drawRect(row.getLeft(), row.getTop(), row.getRight(), row.getBottom(), background);
            if (removeIcon == null) removeIcon = AppCompatResources.getDrawable(recyclerView.getContext(), R.drawable.ic_delete);
            if (retryIcon == null) retryIcon = AppCompatResources.getDrawable(recyclerView.getContext(), R.drawable.ic_sync);
            Drawable icon = remove ? removeIcon : retryIcon;
            if (icon != null) {
                int size = Math.round(24 * recyclerView.getResources().getDisplayMetrics().density);
                int left = remove ? row.getRight() - 2 * size : row.getLeft() + size;
                int top = row.getTop() + (row.getHeight() - size) / 2;
                icon.setTint(MaterialColors.getColor(recyclerView, foreground));
                icon.setBounds(left, top, left + size, top + size);
                icon.draw(canvas);
            }
            canvas.restoreToCount(saved);
        }
        super.onChildDraw(canvas, recyclerView, holder, dx, dy, state, active);
    }

    private WorkInfo job(RecyclerView.ViewHolder holder) {
        int position = holder.getBindingAdapterPosition();
        return position >= 0 && position < adapter.getCurrentList().size()
                ? adapter.getCurrentList().get(position) : null;
    }
}
