package com.audiopile.app.ui.common;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;

import androidx.appcompat.content.res.AppCompatResources;
import androidx.recyclerview.widget.RecyclerView;

import com.audiopile.app.R;
import com.google.android.material.color.MaterialColors;

/** Shares the queue's error-colored removal reveal without owning gestures or changing row data. */
public final class SwipeRemovalDecoration {
    private final Paint background = new Paint();
    private final Drawable removeIcon;

    public SwipeRemovalDecoration(Context context) {
        removeIcon = AppCompatResources.getDrawable(context, R.drawable.ic_delete);
    }

    /** Paint only the revealed area of a left swipe.
     * The caller remains responsible for ItemTouchHelper translation and completion.
     */
    public void draw(Canvas canvas, RecyclerView list, RecyclerView.ViewHolder holder, float dx) {
        if (dx >= 0) return;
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
}
